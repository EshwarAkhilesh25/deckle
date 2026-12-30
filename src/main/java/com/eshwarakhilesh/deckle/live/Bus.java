package com.eshwarakhilesh.deckle.live;

import com.eshwarakhilesh.deckle.text.TextJson;
import java.util.UUID;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Carries short messages to all servers, including the one that sent them.
 *
 * <p>Messages may get lost, and nothing depends on them for correctness. A change is safe in the
 * database before anybody is told, and every server also looks for missed changes by itself.
 */
public interface Bus {
  void publish(Signal signal);

  void subscribe(Consumer<Signal> receiver);

  enum Type {
    /** There are new changes in the log. */
    CHANGED,
    /** Somebody's rights changed, or the document was deleted. */
    ACCESS,
    COMMENTS,
    TITLE,
    /** A server wants to know who is there. */
    ASK,
    HERE,
    LEFT
  }

  /** {@code server} is empty when every server should react, including the sender. */
  record Signal(UUID document, Type type, String server, JsonNode data) {
    static Signal changed(UUID document, String server) {
      return new Signal(document, Type.CHANGED, server, null);
    }

    static Signal presence(UUID document, Type type, String server, JsonNode data) {
      return new Signal(document, type, server, data);
    }

    public static Signal access(UUID document) {
      return new Signal(document, Type.ACCESS, "", null);
    }

    public static Signal comments(UUID document) {
      return new Signal(document, Type.COMMENTS, "", null);
    }

    public static Signal title(UUID document, String title) {
      return new Signal(
          document, Type.TITLE, "", TextJson.MAPPER.createObjectNode().put("title", title));
    }

    String write() {
      ObjectNode node = TextJson.MAPPER.createObjectNode();
      node.put("document", document.toString()).put("type", type.name()).put("server", server);
      node.set("data", data);
      return TextJson.write(node);
    }

    static Signal read(String json) {
      JsonNode node = TextJson.MAPPER.readTree(json);
      return new Signal(
          UUID.fromString(node.get("document").stringValue()),
          Type.valueOf(node.get("type").stringValue()),
          node.get("server").stringValue(),
          node.get("data"));
    }
  }
}
