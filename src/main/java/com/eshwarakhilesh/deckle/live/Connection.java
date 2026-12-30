package com.eshwarakhilesh.deckle.live;

import com.eshwarakhilesh.deckle.accounts.SignedIn;
import com.eshwarakhilesh.deckle.documents.Role;
import com.eshwarakhilesh.deckle.text.Id;
import com.eshwarakhilesh.deckle.text.TextJson;
import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.node.ObjectNode;

/**
 * One open browser tab. Messages wait in a queue and are written by a thread of their own, so a
 * slow network never holds up the other people in the document.
 */
class Connection {
  private static final int MOST_WAITING = 2000;
  private static final double PER_SECOND = 60;
  private static final double BURST = 300;
  private static final TextMessage STOP = new TextMessage("");

  final SignedIn user;
  volatile Role role;
  volatile ChangeLog.Site site;
  volatile Room room;
  Id from;
  Id to;

  private final WebSocketSession session;
  private final BlockingQueue<TextMessage> outbox = new ArrayBlockingQueue<>(MOST_WAITING);
  private volatile CloseStatus closing;
  private volatile long lastHeard = System.nanoTime();
  private double allowance = BURST;

  Connection(WebSocketSession session, SignedIn user) {
    this.session = session;
    this.user = user;
    Thread.ofVirtual().name("to-", 0).start(this::write);
  }

  void send(TextMessage message) {
    if (closing == null && !outbox.offer(message)) {
      // Too slow to keep up. The browser reconnects and catches up in one go.
      cut(CloseStatus.SESSION_NOT_RELIABLE);
    }
  }

  /** Tells the browser why it can't go on, and hangs up. It will not try again by itself. */
  void refuse(String reason, String message) {
    ObjectNode node = TextJson.MAPPER.createObjectNode();
    node.put("t", "refused").put("reason", reason).put("message", message);
    send(new TextMessage(TextJson.write(node)));
    close(CloseStatus.POLICY_VIOLATION);
  }

  /** Closes after everything already queued has been written. */
  void close(CloseStatus status) {
    if (closing == null) {
      closing = status;
      if (!outbox.offer(STOP)) {
        cut(status);
      }
    }
  }

  boolean isClosing() {
    return closing != null;
  }

  private void cut(CloseStatus status) {
    closing = status;
    outbox.clear();
    outbox.offer(STOP);
    try {
      session.close(status);
    } catch (IOException e) {
      // It is gone already, which is what we wanted.
    }
  }

  private void write() {
    try {
      while (true) {
        TextMessage message = outbox.take();
        if (message == STOP) {
          session.close(closing);
          return;
        }
        session.sendMessage(message);
      }
    } catch (IOException | IllegalStateException e) {
      cut(CloseStatus.SESSION_NOT_RELIABLE);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** Notes a sign of life, and says whether the tab still behaves like a person typing. */
  boolean allow() {
    long now = System.nanoTime();
    allowance = Math.min(BURST, allowance + (now - lastHeard) / 1e9 * PER_SECOND);
    lastHeard = now;
    if (allowance < 1) {
      return false;
    }
    allowance--;
    return true;
  }

  boolean silentFor(long seconds) {
    return System.nanoTime() - lastHeard > seconds * 1_000_000_000L;
  }

  /** What the others get to see. */
  ObjectNode person() {
    ObjectNode person = TextJson.MAPPER.createObjectNode();
    person.put("site", site.site()).put("name", user.name()).put("color", site.color());
    person.put("account", user.id().toString()).put("canEdit", role.canEdit());
    if (from != null && to != null) {
      person.putArray("from").add(from.counter()).add(from.site());
      person.putArray("to").add(to.counter()).add(to.site());
    }
    return person;
  }
}
