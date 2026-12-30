package com.eshwarakhilesh.deckle.live;

import com.eshwarakhilesh.deckle.documents.Role;
import com.eshwarakhilesh.deckle.live.Bus.Signal;
import com.eshwarakhilesh.deckle.live.Bus.Type;
import com.eshwarakhilesh.deckle.live.ChangeLog.Change;
import com.eshwarakhilesh.deckle.live.ChangeLog.Loaded;
import com.eshwarakhilesh.deckle.live.ChangeLog.Site;
import com.eshwarakhilesh.deckle.text.Id;
import com.eshwarakhilesh.deckle.text.Op;
import com.eshwarakhilesh.deckle.text.SharedText;
import com.eshwarakhilesh.deckle.text.TextJson;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.util.RawValue;

/**
 * An open document on this server, with everybody who is connected here.
 *
 * <p>All work is done by one thread, one task at a time, so nothing in here needs a lock. The same
 * document may be open on other servers too. They never talk about its content: each writes to the
 * log in the database, wakes the others, and reads what they wrote.
 */
class Room implements Runnable {
  sealed interface Task {}

  record Join(Connection connection, Integer site, Long since) implements Task {}

  record Submit(Connection connection, int site, long n, List<Op> ops) implements Task {}

  record Cursor(Connection connection, Id from, Id to) implements Task {}

  record Check(Connection connection) implements Task {}

  record Leave(Connection connection) implements Task {}

  record Heard(Signal signal) implements Task {}

  record Stop() implements Task {}

  /** One submission can't be accepted. The others are not affected. */
  private static final class Refused extends RuntimeException {
    final Submit submit;
    final String reason;

    Refused(Submit submit, String reason, String message) {
      super(message, null, false, false);
      this.submit = submit;
      this.reason = reason;
    }
  }

  private record Guest(JsonNode person, String server, long heardAt) {}

  private static final Logger log = LoggerFactory.getLogger(Room.class);
  private static final long SECOND = 1_000_000_000L;
  private static final long BUNDLE = 15_000_000L;
  private static final int CHANGES_PER_MESSAGE = 200;

  final UUID id;
  volatile Thread thread;
  final BlockingQueue<Task> inbox = new LinkedBlockingQueue<>();
  private final Rooms rooms;
  private final ChangeLog changes;
  private final Map<Integer, Connection> connections = new LinkedHashMap<>();
  private final Map<Integer, Guest> guests = new HashMap<>();

  /** Null until first needed, and again after a failure in the middle of a change. */
  private SharedText text;

  /** Everybody connected here has seen everything up to this change. */
  volatile long seq = -1;

  private long snapshotSeq;
  private long bodySeq;
  private long lastBodySave;
  private long lastBroadcast = System.nanoTime();
  private long lastGreeting = System.nanoTime();
  private long lastAccessCheck = System.nanoTime();
  private long emptySince = System.nanoTime();

  Room(UUID id, Rooms rooms, ChangeLog changes) {
    this.id = id;
    this.rooms = rooms;
    this.changes = changes;
  }

  @Override
  public void run() {
    rooms.bus.publish(Signal.presence(id, Type.ASK, rooms.server, null));
    List<Task> tasks = new ArrayList<>();
    while (true) {
      tasks.clear();
      try {
        Task first = inbox.poll(1, TimeUnit.SECONDS);
        if (first != null) {
          bundle();
          tasks.add(first);
          inbox.drainTo(tasks, 1000);
        }
        if (!work(tasks) || !tick()) {
          return;
        }
      } catch (InterruptedException e) {
        return;
      } catch (RuntimeException e) {
        // Browsers keep whatever was not confirmed and send it again after reconnecting.
        log.error("Document {} failed, disconnecting its {} people", id, connections.size(), e);
        text = null;
        tasks.forEach(
            task -> {
              if (task instanceof Join join) {
                join.connection().close(CloseStatus.SERVER_ERROR);
              }
            });
        List.copyOf(connections.values()).forEach(c -> c.close(CloseStatus.SERVER_ERROR));
        connections.clear();
      }
    }
  }

  /**
   * Waits a moment if the last message to everybody was only just sent. A lone change passes
   * without delay, while hundreds per second leave in a few bundles instead of one by one.
   */
  private void bundle() throws InterruptedException {
    long wait = BUNDLE - (System.nanoTime() - lastBroadcast);
    if (wait > 0) {
      TimeUnit.NANOSECONDS.sleep(wait);
    }
  }

  /** Submissions that arrived together are stored in one transaction. */
  private boolean work(List<Task> tasks) {
    List<Submit> submits = new ArrayList<>();
    for (Task task : tasks) {
      if (task instanceof Submit submit) {
        submits.add(submit);
        continue;
      }
      commit(submits);
      submits.clear();
      switch (task) {
        case Join join -> join(join);
        case Leave leave -> leave(leave.connection());
        case Cursor cursor -> move(cursor);
        case Check check -> check(check.connection());
        case Heard heard -> hear(heard.signal());
        case Stop stop -> {
          saveBody();
          connections.values().forEach(c -> c.close(CloseStatus.GOING_AWAY));
          return false;
        }
        case Submit submit -> throw new IllegalStateException();
      }
    }
    commit(submits);
    return true;
  }

  // ---------- the document ----------

  private void ensureLoaded() {
    if (text == null) {
      Loaded loaded = changes.load(id, seq < 0 ? Long.MAX_VALUE : seq);
      text = loaded.text();
      seq = loaded.seq();
      snapshotSeq = loaded.snapshotSeq();
    }
  }

  /** Applies and passes on what other servers have added to the log. */
  private void catchUp(long upTo) {
    ensureLoaded();
    List<Change> missed = changes.after(id, seq, upTo);
    if (!missed.isEmpty()) {
      missed.forEach(change -> ChangeLog.ops(change.ops()).forEach(text::apply));
      seq = missed.getLast().seq();
      broadcast(missed);
    }
  }

  private void commit(List<Submit> submits) {
    List<Submit> waiting = new ArrayList<>(submits);
    while (!waiting.isEmpty()) {
      try {
        List<Change> added = rooms.commits.record(() -> store(waiting));
        if (!added.isEmpty()) {
          seq = added.getLast().seq();
          broadcast(added);
          rooms.bus.publish(Signal.changed(id, rooms.server));
          rooms.changes.increment(added.size());
          takeSnapshot();
        }
        return;
      } catch (Refused e) {
        text = null;
        Connection connection = e.submit.connection();
        connection.refuse(e.reason, e.getMessage());
        waiting.removeIf(submit -> submit.connection() == connection);
      }
    }
  }

  private List<Change> store(List<Submit> submits) {
    return rooms.transaction.execute(
        status -> {
          long next = changes.lockHead(id);
          // From here on nobody else can add changes, so what we check is what we store.
          catchUp(next);
          Map<Integer, Site> sites =
              changes.sites(id, submits.stream().map(Submit::site).collect(Collectors.toSet()));
          Map<Integer, Long> received = new HashMap<>();
          sites.forEach((site, row) -> received.put(site, row.received()));
          List<Change> added = new ArrayList<>();
          for (Submit submit : submits) {
            Site site = sites.get(submit.site());
            if (!submit.connection().role.canEdit()) {
              throw new Refused(submit, "read-only", "You can read this document but not change it");
            }
            if (site == null || !site.accountId().equals(submit.connection().user.id())) {
              throw new Refused(submit, "malformed", "This tab doesn't belong to you");
            }
            long last = received.get(submit.site());
            if (submit.n() <= last) {
              repeat(submit);
              continue;
            }
            if (submit.n() > last + 1) {
              throw new Refused(submit, "malformed", "A change is missing before this one");
            }
            apply(submit);
            received.put(submit.site(), submit.n());
            String ops = TextJson.write(TextJson.writeOps(submit.ops()));
            added.add(new Change(++next, submit.site(), submit.n(), ops));
          }
          if (!added.isEmpty()) {
            changes.append(id, added);
            changes.received(id, received);
          }
          return added;
        });
  }

  private void apply(Submit submit) {
    try {
      for (Op op : submit.ops()) {
        text.check(op, submit.site());
        text.apply(op);
      }
    } catch (IllegalArgumentException e) {
      throw new Refused(submit, "malformed", e.getMessage());
    }
    if (text.size() > rooms.settings.maxDocumentSize()) {
      throw new Refused(submit, "full", "This document has reached its largest size");
    }
  }

  /** The browser didn't hear our answer the first time, so it gets only the answer again. */
  private static void repeat(Submit submit) {
    ObjectNode node = message("received");
    node.put("site", submit.site()).put("n", submit.n());
    submit.connection().send(new TextMessage(TextJson.write(node)));
  }

  private void takeSnapshot() {
    if (seq - snapshotSeq >= rooms.settings.snapshotEvery()) {
      snapshotSeq = seq;
      changes.saveSnapshot(id, seq, TextJson.write(TextJson.writeState(text)));
    }
  }

  private void saveBody() {
    if (text != null && seq > bodySeq) {
      changes.saveBody(id, seq, text.toString());
      bodySeq = seq;
    }
    lastBodySave = System.nanoTime();
  }

  // ---------- people ----------

  private void join(Join join) {
    Connection connection = join.connection();
    if (connection.isClosing()) {
      // Given up while it was waiting here. It must not take the place of its successor.
      return;
    }
    Role role = rooms.documents.role(id, connection.user.id()).orElse(null);
    if (role == null) {
      connection.refuse("no-access", "This document doesn't exist or isn't shared with you");
      return;
    }
    catchUp(Long.MAX_VALUE);
    Site site = join.site() == null ? null : changes.sites(id, List.of(join.site())).get(join.site());
    boolean returning = site != null && site.accountId().equals(connection.user.id());
    if (!returning) {
      site = changes.addSite(id, connection.user.id());
    }
    connection.role = role;
    connection.site = site;
    Connection old = connections.put(site.site(), connection);
    if (old != null && old != connection) {
      old.close(CloseStatus.NORMAL);
    }
    guests.remove(site.site());

    ObjectNode welcome = message("welcome");
    welcome.put("site", site.site()).put("color", site.color()).put("received", site.received());
    welcome.put("role", role.name()).put("server", rooms.server).put("title", changes.title(id));
    ArrayNode people = welcome.putArray("people");
    connections.values().stream().filter(c -> c != connection).forEach(c -> people.add(c.person()));
    guests.values().forEach(guest -> people.add(guest.person()));
    if (returning && join.since() != null && join.since() <= seq) {
      connection.send(new TextMessage(TextJson.write(welcome)));
      send(List.of(connection), changes.after(id, join.since(), seq));
    } else {
      welcome.put("seq", seq).set("state", TextJson.writeState(text));
      connection.send(new TextMessage(TextJson.write(welcome)));
    }
    announce(connection);
  }

  private void leave(Connection connection) {
    if (connection.site == null || !connections.remove(connection.site.site(), connection)) {
      return;
    }
    emptySince = System.nanoTime();
    ObjectNode left = TextJson.MAPPER.createObjectNode().put("site", connection.site.site());
    tellOthers(connection, "left", left);
    rooms.bus.publish(Signal.presence(id, Type.LEFT, rooms.server, left));
  }

  private void move(Cursor cursor) {
    cursor.connection().from = cursor.from();
    cursor.connection().to = cursor.to();
    announce(cursor.connection());
  }

  private void announce(Connection connection) {
    ObjectNode person = connection.person();
    tellOthers(connection, "here", person);
    rooms.bus.publish(Signal.presence(id, Type.HERE, rooms.server, person));
  }

  private void tellOthers(Connection sender, String type, JsonNode person) {
    ObjectNode node = message(type);
    node.set("person", person);
    TextMessage message = new TextMessage(TextJson.write(node));
    connections.values().stream().filter(c -> c != sender).forEach(c -> c.send(message));
  }

  private void hear(Signal signal) {
    boolean ownPresence = signal.server().equals(rooms.server);
    switch (signal.type()) {
      case CHANGED -> {
        if (!ownPresence) {
          catchUp(Long.MAX_VALUE);
        }
      }
      case ACCESS -> checkAccess();
      case COMMENTS -> sendAll(message("comments"));
      case TITLE -> {
        ObjectNode node = message("title");
        node.set("title", signal.data().get("title"));
        sendAll(node);
      }
      case ASK -> {
        if (!ownPresence) {
          greet();
        }
      }
      case HERE -> {
        int site = signal.data().get("site").intValue();
        if (!ownPresence && !connections.containsKey(site)) {
          guests.put(site, new Guest(signal.data(), signal.server(), System.nanoTime()));
          tellOthers(null, "here", signal.data());
        }
      }
      case LEFT -> {
        int site = signal.data().get("site").intValue();
        Guest guest = guests.get(site);
        // Somebody who moved to another server is still here, whatever the old server says.
        if (guest != null && guest.server().equals(signal.server())) {
          guests.remove(site);
          tellOthers(null, "left", signal.data());
        }
      }
    }
  }

  private void greet() {
    lastGreeting = System.nanoTime();
    connections
        .values()
        .forEach(c -> rooms.bus.publish(Signal.presence(id, Type.HERE, rooms.server, c.person())));
  }

  private void checkAccess() {
    lastAccessCheck = System.nanoTime();
    for (Connection connection : List.copyOf(connections.values())) {
      Role role = rooms.documents.role(id, connection.user.id()).orElse(null);
      if (role == null) {
        connection.refuse("no-access", "You no longer have access to this document");
        leave(connection);
      } else if (role != connection.role) {
        connection.role = role;
        connection.send(new TextMessage(TextJson.write(message("role").put("role", role.name()))));
      }
    }
  }

  /** Lets a browser compare its copy with ours. */
  private void check(Connection connection) {
    ensureLoaded();
    ObjectNode node = message("check").put("seq", seq).put("fingerprint", text.fingerprint());
    connection.send(new TextMessage(TextJson.write(node)));
  }

  // ---------- regular work ----------

  /** Returns false when the room has been closed because nobody needs it any more. */
  private boolean tick() {
    long now = System.nanoTime();
    if (now - lastBodySave > 3 * SECOND) {
      saveBody();
    }
    if (now - lastGreeting > 4 * SECOND) {
      greet();
      for (Connection connection : List.copyOf(connections.values())) {
        if (connection.silentFor(35)) {
          connection.close(CloseStatus.SESSION_NOT_RELIABLE);
          leave(connection);
        }
      }
      // A server that stopped without saying goodbye can't sign its people off.
      List.copyOf(guests.entrySet()).stream()
          .filter(entry -> now - entry.getValue().heardAt() > 12 * SECOND)
          .forEach(
              entry -> {
                guests.remove(entry.getKey());
                tellOthers(null, "left", entry.getValue().person());
              });
    }
    if (now - lastAccessCheck > 15 * SECOND) {
      checkAccess();
    }
    if (connections.isEmpty() && now - emptySince > rooms.settings.idleTime().toNanos()) {
      saveBody();
      return !rooms.retire(this);
    }
    return true;
  }

  // ---------- messages ----------

  private static ObjectNode message(String type) {
    return TextJson.MAPPER.createObjectNode().put("t", type);
  }

  private void sendAll(ObjectNode node) {
    TextMessage message = new TextMessage(TextJson.write(node));
    connections.values().forEach(connection -> connection.send(message));
  }

  private void broadcast(List<Change> list) {
    send(List.copyOf(connections.values()), list);
    lastBroadcast = System.nanoTime();
  }

  /**
   * Everybody gets the same message, and the writer recognises its own changes in it. That is also
   * the receipt: a change comes back only after it is safe in the database.
   */
  private static void send(List<Connection> receivers, List<Change> list) {
    for (int from = 0; from < list.size(); from += CHANGES_PER_MESSAGE) {
      ObjectNode node = message("changes");
      ArrayNode array = node.putArray("list");
      for (Change change : list.subList(from, Math.min(list.size(), from + CHANGES_PER_MESSAGE))) {
        ObjectNode item = array.addObject();
        item.put("seq", change.seq()).put("site", change.site()).put("n", change.n());
        item.putRawValue("ops", new RawValue(change.ops()));
      }
      TextMessage message = new TextMessage(TextJson.write(node));
      receivers.forEach(connection -> connection.send(message));
    }
  }
}
