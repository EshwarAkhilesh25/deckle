package com.eshwarakhilesh.deckle.live;

import com.eshwarakhilesh.deckle.DeckleProperties;
import com.eshwarakhilesh.deckle.accounts.SignedIn;
import com.eshwarakhilesh.deckle.accounts.Tickets;
import com.eshwarakhilesh.deckle.text.Id;
import com.eshwarakhilesh.deckle.text.TextJson;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.Authentication;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * Translates messages from browsers into tasks for a {@link Room}.
 *
 * <p>A browser sends {@code open} once, then {@code change}, {@code cursor}, {@code check} and
 * {@code ping}. docs/DESIGN.md lists all messages.
 */
class LiveSocket extends TextWebSocketHandler {
  private static final String CONNECTION = "connection";
  private final Rooms rooms;
  private final Tickets tickets;

  LiveSocket(Rooms rooms, Tickets tickets) {
    this.rooms = rooms;
    this.tickets = tickets;
  }

  @Override
  public void afterConnectionEstablished(WebSocketSession session) {
    SignedIn user = who(session);
    if (user != null) {
      session.getAttributes().put(CONNECTION, new Connection(session, user));
    }
  }

  /** By the ticket, if the page comes from another address, or else by the session cookie. */
  private SignedIn who(WebSocketSession session) {
    String query = session.getUri() == null ? null : session.getUri().getQuery();
    if (query != null && query.startsWith("ticket=")) {
      return tickets.read(query.substring("ticket=".length())).orElse(null);
    }
    return session.getPrincipal() instanceof Authentication authentication
            && authentication.getPrincipal() instanceof SignedIn user
        ? user
        : null;
  }

  @Override
  protected void handleTextMessage(WebSocketSession session, TextMessage message) {
    Connection connection = (Connection) session.getAttributes().get(CONNECTION);
    if (connection == null) {
      return;
    }
    if (!connection.allow()) {
      connection.close(CloseStatus.POLICY_VIOLATION.withReason("Too many messages"));
      return;
    }
    try {
      handle(connection, TextJson.MAPPER.readTree(message.getPayload()));
    } catch (JacksonException | IllegalArgumentException e) {
      connection.refuse("malformed", "The message can't be read");
    }
  }

  private void handle(Connection connection, JsonNode message) {
    String type = message.path("t").asString("");
    Room room = connection.room;
    if (type.equals("open") && room == null) {
      rooms.join(
          UUID.fromString(message.path("document").asString("")),
          connection,
          message.path("site").isInt() ? message.get("site").intValue() : null,
          message.path("since").isIntegralNumber() ? message.get("since").longValue() : null);
      return;
    }
    if (type.equals("ping")) {
      connection.send(
          new TextMessage(
              TextJson.MAPPER
                  .createObjectNode()
                  .put("t", "pong")
                  .put("at", message.path("at").asDouble(0))
                  .toString()));
      return;
    }
    if (room == null) {
      throw new IllegalArgumentException("Nothing is open");
    }
    room.inbox.add(
        switch (type) {
          case "change" ->
              new Room.Submit(
                  connection,
                  message.path("site").asInt(-1),
                  message.path("n").asLong(0),
                  TextJson.readOps(message.path("ops")));
          case "cursor" -> new Room.Cursor(connection, id(message.get("from")), id(message.get("to")));
          case "check" -> new Room.Check(connection);
          default -> throw new IllegalArgumentException("Unknown message");
        });
  }

  private static Id id(JsonNode node) {
    return node == null || !node.isArray() || node.size() != 2
        ? null
        : new Id(node.get(0).asLong(0), node.get(1).asInt(0));
  }

  @Override
  public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
    Connection connection = (Connection) session.getAttributes().get(CONNECTION);
    if (connection != null) {
      connection.close(status);
      if (connection.room != null) {
        connection.room.inbox.add(new Room.Leave(connection));
      }
    }
  }

  @Configuration
  @EnableWebSocket
  static class Setup implements WebSocketConfigurer {
    private final Rooms rooms;
    private final Tickets tickets;
    private final DeckleProperties settings;

    Setup(Rooms rooms, Tickets tickets, DeckleProperties settings) {
      this.rooms = rooms;
      this.tickets = tickets;
      this.settings = settings;
    }

    /** Only our own pages may connect: those from this address, and from the ones in WEB_URLS. */
    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
      var handler = registry.addHandler(new LiveSocket(rooms, tickets), "/live");
      if (!settings.webUrls().isEmpty()) {
        handler.setAllowedOrigins(settings.webUrls().toArray(String[]::new));
      }
    }

    @Bean
    ServletServerContainerFactoryBean webSocketLimits() {
      ServletServerContainerFactoryBean limits = new ServletServerContainerFactoryBean();
      limits.setMaxTextMessageBufferSize(64 * 1024);
      return limits;
    }
  }
}
