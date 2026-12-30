package com.eshwarakhilesh.deckle.live;

import jakarta.annotation.PreDestroy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.stereotype.Component;

/** Uses the notifications built into PostgreSQL, so a small installation needs nothing else. */
@Component
@ConditionalOnProperty(name = "deckle.bus", havingValue = "postgres", matchIfMissing = true)
class PostgresBus implements Bus {
  private static final Logger log = LoggerFactory.getLogger(PostgresBus.class);

  private final List<Consumer<Signal>> receivers = new CopyOnWriteArrayList<>();
  private final BlockingQueue<Signal> outbox = new ArrayBlockingQueue<>(10_000);
  private final JdbcConnectionDetails database;
  private volatile boolean running = true;

  PostgresBus(JdbcConnectionDetails database) {
    this.database = database;
    Thread.ofVirtual().name("bus-in").start(() -> keepTrying(this::receive));
    Thread.ofVirtual().name("bus-out").start(() -> keepTrying(this::send));
  }

  @Override
  public void publish(Signal signal) {
    outbox.offer(signal);
  }

  @Override
  public void subscribe(Consumer<Signal> receiver) {
    receivers.add(receiver);
  }

  private interface Work {
    void run(Connection connection) throws SQLException, InterruptedException;
  }

  private void keepTrying(Work work) {
    while (running) {
      try (Connection connection =
          DriverManager.getConnection(
              database.getJdbcUrl(), database.getUsername(), database.getPassword())) {
        work.run(connection);
      } catch (InterruptedException e) {
        return;
      } catch (SQLException e) {
        if (running) {
          log.warn("The connection between servers failed, trying again: {}", e.getMessage());
          pause();
        }
      }
    }
  }

  private void receive(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute("listen deckle");
    }
    PGConnection postgres = connection.unwrap(PGConnection.class);
    while (running) {
      PGNotification[] notifications = postgres.getNotifications(1000);
      if (notifications == null) {
        continue;
      }
      for (PGNotification notification : notifications) {
        Signal signal = Signal.read(notification.getParameter());
        receivers.forEach(receiver -> receiver.accept(signal));
      }
    }
  }

  /** Sends everything that is waiting at once. Under load this turns hundreds of trips into one. */
  private void send(Connection connection) throws SQLException, InterruptedException {
    try (var statement =
        connection.prepareStatement("select pg_notify('deckle', signal) from unnest(?) signal")) {
      while (running) {
        List<Signal> signals = new ArrayList<>(List.of(outbox.take()));
        outbox.drainTo(signals, 500);
        Set<String> distinct = new LinkedHashSet<>();
        signals.forEach(signal -> distinct.add(signal.write()));
        statement.setArray(1, connection.createArrayOf("text", distinct.toArray()));
        statement.execute();
      }
    }
  }

  private static void pause() {
    try {
      Thread.sleep(500);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @PreDestroy
  void stop() {
    running = false;
  }
}
