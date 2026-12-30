package com.eshwarakhilesh.deckle.live;

import com.eshwarakhilesh.deckle.DeckleProperties;
import com.eshwarakhilesh.deckle.documents.DocumentService;
import com.eshwarakhilesh.deckle.live.Bus.Signal;
import com.eshwarakhilesh.deckle.live.Bus.Type;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** The documents that are open on this server. */
@Component
class Rooms {
  private static final Logger log = LoggerFactory.getLogger(Rooms.class);

  final String server;
  final DeckleProperties settings;
  final DocumentService documents;
  final Bus bus;
  final TransactionTemplate transaction;
  final Timer commits;
  final Counter changes;
  private final ChangeLog changeLog;
  private final Map<UUID, Room> open = new ConcurrentHashMap<>();
  private volatile boolean running = true;

  Rooms(
      DeckleProperties settings,
      DocumentService documents,
      Bus bus,
      TransactionTemplate transaction,
      ChangeLog changeLog,
      MeterRegistry metrics) {
    this.server = settings.serverName();
    this.settings = settings;
    this.documents = documents;
    this.bus = bus;
    this.transaction = transaction;
    this.changeLog = changeLog;
    this.commits = metrics.timer("deckle.commits");
    this.changes = metrics.counter("deckle.changes");
    metrics.gaugeMapSize("deckle.open.documents", io.micrometer.core.instrument.Tags.empty(), open);
    bus.subscribe(this::hear);
    Thread.ofVirtual().name("missed-changes").start(this::lookForMissedChanges);
  }

  void join(UUID document, Connection connection, Integer site, Long since) {
    open.compute(
        document,
        (id, room) -> {
          Room target = room;
          if (target == null) {
            target = new Room(id, this, changeLog);
            target.thread = Thread.ofVirtual().name("room-" + id).start(target);
          }
          connection.room = target;
          target.inbox.add(new Room.Join(connection, site, since));
          return target;
        });
  }

  /** Closes a room, unless somebody came in at the last moment. */
  boolean retire(Room room) {
    return open.computeIfPresent(room.id, (id, current) -> room.inbox.isEmpty() ? null : current)
        == null;
  }

  private void hear(Signal signal) {
    Room room = open.get(signal.document());
    if (room != null) {
      room.inbox.add(new Room.Heard(signal));
    }
  }

  /** Signals between servers can get lost. The log can't, so we compare with it regularly. */
  private void lookForMissedChanges() {
    while (running) {
      try {
        Thread.sleep(Duration.ofSeconds(2));
        changeLog
            .heads(open.keySet())
            .forEach(
                (id, head) -> {
                  Room room = open.get(id);
                  if (room != null && room.seq >= 0 && head > room.seq) {
                    room.inbox.add(new Room.Heard(new Signal(id, Type.CHANGED, "", null)));
                  }
                });
      } catch (InterruptedException e) {
        return;
      } catch (RuntimeException e) {
        if (running) {
          log.warn("Could not look for missed changes: {}", e.getMessage());
        }
      }
    }
  }

  /** Lets every room finish what it is doing while the database is still there. */
  @PreDestroy
  void stop() throws InterruptedException {
    running = false;
    open.values().forEach(room -> room.inbox.add(new Room.Stop()));
    for (Room room : open.values()) {
      room.thread.join(Duration.ofSeconds(3));
    }
  }
}
