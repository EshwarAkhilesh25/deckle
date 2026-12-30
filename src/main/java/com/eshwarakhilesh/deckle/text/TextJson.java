package com.eshwarakhilesh.deckle.text;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Pattern;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The compact form in which operations and documents travel and are stored.
 *
 * <pre>
 *   insert  {"i":[counter,site],"a":[counter,site] or null,"t":"text","m":{"bold":true}}
 *   delete  {"d":[[counter,site,length],...]}
 *   format  {"i":[counter,site],"f":[[counter,site,length],...],"m":{"bold":null}}
 *   state   [[counter,site,"text" or length,{"bold":[true,counter,site]}],...]
 * </pre>
 */
public final class TextJson {
  /** Escapes everything beyond ASCII, so even half of an emoji survives storage. */
  public static final JsonMapper MAPPER =
      JsonMapper.builder().enable(JsonWriteFeature.ESCAPE_NON_ASCII).build();

  private static final int MOST_OPS = 5000;
  private static final long LARGEST_COUNTER = 1L << 50;
  private static final Pattern LINK = Pattern.compile("(?i)(https?://|mailto:)\\S{1,2000}");

  private TextJson() {}

  /** Use this instead of {@code toString()}, which doesn't escape. */
  public static String write(JsonNode node) {
    return MAPPER.writeValueAsString(node);
  }

  // ---------- operations ----------

  /** Reads operations from outside. Anything that doesn't look right is refused. */
  public static List<Op> readOps(JsonNode node) {
    require(node.isArray() && !node.isEmpty() && node.size() <= MOST_OPS, "ops");
    List<Op> ops = new ArrayList<>();
    for (JsonNode op : node) {
      if (op.has("d")) {
        ops.add(new Op.Delete(spans(op.get("d"))));
      } else if (op.has("f")) {
        Map<String, Object> marks = marks(op.get("m"));
        require(!marks.isEmpty(), "m");
        ops.add(new Op.Format(id(op.get("i")), spans(op.get("f")), marks));
      } else {
        require(op.path("t").isString(), "t");
        JsonNode after = op.path("a");
        ops.add(
            new Op.Insert(
                id(op.get("i")),
                after.isNull() || after.isMissingNode() ? null : id(after),
                op.get("t").stringValue(),
                marks(op.get("m"))));
      }
    }
    return ops;
  }

  public static ArrayNode writeOps(List<Op> ops) {
    ArrayNode array = MAPPER.createArrayNode();
    for (Op op : ops) {
      ObjectNode node = array.addObject();
      switch (op) {
        case Op.Insert insert -> {
          writeId(node.putArray("i"), insert.id());
          if (insert.after() != null) {
            writeId(node.putArray("a"), insert.after());
          }
          node.put("t", insert.text());
          if (!insert.marks().isEmpty()) {
            writeMarks(node, insert.marks());
          }
        }
        case Op.Delete delete -> writeSpans(node.putArray("d"), delete.spans());
        case Op.Format format -> {
          writeId(node.putArray("i"), format.id());
          writeSpans(node.putArray("f"), format.spans());
          writeMarks(node, format.marks());
        }
      }
    }
    return array;
  }

  private static Id id(JsonNode node) {
    require(node != null && node.isArray() && node.size() == 2, "id");
    return new Id(counter(node.get(0)), site(node.get(1)));
  }

  private static long counter(JsonNode node) {
    require(node.isIntegralNumber() && node.canConvertToLong(), "counter");
    long counter = node.longValue();
    require(counter > 0 && counter < LARGEST_COUNTER, "counter");
    return counter;
  }

  private static int site(JsonNode node) {
    require(node.isIntegralNumber() && node.canConvertToInt() && node.intValue() >= 0, "site");
    return node.intValue();
  }

  private static List<Span> spans(JsonNode node) {
    require(node.isArray() && !node.isEmpty(), "spans");
    List<Span> spans = new ArrayList<>();
    for (JsonNode span : node) {
      require(span.isArray() && span.size() == 3, "span");
      require(span.get(2).canConvertToInt() && span.get(2).intValue() > 0, "length");
      spans.add(new Span(counter(span.get(0)), site(span.get(1)), span.get(2).intValue()));
    }
    return spans;
  }

  private static Map<String, Object> marks(JsonNode node) {
    if (node == null || node.isNull()) {
      return Map.of();
    }
    require(node.isObject(), "m");
    Map<String, Object> marks = new LinkedHashMap<>();
    node.properties()
        .forEach(entry -> marks.put(entry.getKey(), mark(entry.getKey(), entry.getValue())));
    return marks;
  }

  /** The formats a document can have. Null means "remove it". */
  private static Object mark(String name, JsonNode value) {
    if (value.isNull()) {
      return switch (name) {
        case "bold", "italic", "underline", "strike", "code", "link", "header", "list", "indent",
            "blockquote", "code-block" ->
            null;
        default -> throw new IllegalArgumentException("Unknown format");
      };
    }
    boolean valid =
        switch (name) {
          case "bold", "italic", "underline", "strike", "code", "blockquote" ->
              value.isBoolean() && value.booleanValue();
          case "code-block" ->
              value.isBoolean() || value.isString() && value.stringValue().equals("plain");
          case "header" -> value.isInt() && value.intValue() >= 1 && value.intValue() <= 3;
          case "indent" -> value.isInt() && value.intValue() >= 1 && value.intValue() <= 8;
          case "list" ->
              value.isString()
                  && List.of("ordered", "bullet", "checked", "unchecked")
                      .contains(value.stringValue());
          // Anything but a web or mail address could run code when somebody clicks it.
          case "link" -> value.isString() && LINK.matcher(value.stringValue()).matches();
          default -> false;
        };
    require(valid, "format");
    return plain(value);
  }

  private static Object plain(JsonNode value) {
    return value.isNull()
        ? null
        : value.isBoolean()
            ? (Object) value.booleanValue()
            : value.isInt() ? (Object) value.intValue() : value.stringValue();
  }

  private static JsonNode node(Object mark) {
    return switch (mark) {
      case null -> MAPPER.nullNode();
      case Boolean flag -> MAPPER.getNodeFactory().booleanNode(flag);
      case Integer number -> MAPPER.getNodeFactory().numberNode(number);
      default -> MAPPER.getNodeFactory().stringNode((String) mark);
    };
  }

  private static void require(boolean condition, String what) {
    if (!condition) {
      throw new IllegalArgumentException("Malformed operation: " + what);
    }
  }

  private static void writeId(ArrayNode node, Id id) {
    node.add(id.counter()).add(id.site());
  }

  private static void writeSpans(ArrayNode node, List<Span> spans) {
    spans.forEach(
        span -> node.addArray().add(span.counter()).add(span.site()).add(span.length()));
  }

  private static void writeMarks(ObjectNode node, Map<String, Object> marks) {
    ObjectNode object = node.putObject("m");
    marks.forEach((name, value) -> object.set(name, node(value)));
  }

  // ---------- whole documents ----------

  public static ArrayNode writeState(SharedText text) {
    ArrayNode state = MAPPER.createArrayNode();
    for (SharedText.Run run : text.runs()) {
      ArrayNode node = state.addArray().add(run.counter).add(run.site);
      if (run.text == null) {
        node.add(run.length);
      } else {
        node.add(run.text);
      }
      if (!run.marks.isEmpty()) {
        ObjectNode marks = node.addObject();
        run.marks.forEach(
            (name, mark) -> {
              ArrayNode value = marks.putArray(name);
              value.add(node(mark.value()));
              writeId(value, mark.setBy());
            });
      }
    }
    return state;
  }

  public static SharedText readState(JsonNode state) {
    List<SharedText.Run> runs = new ArrayList<>();
    for (JsonNode node : state) {
      SortedMap<String, SharedText.Mark> marks = new TreeMap<>();
      if (node.size() > 3) {
        node.get(3)
            .properties()
            .forEach(
                entry -> {
                  JsonNode mark = entry.getValue();
                  marks.put(
                      entry.getKey(),
                      new SharedText.Mark(
                          plain(mark.get(0)),
                          new Id(mark.get(1).longValue(), mark.get(2).intValue())));
                });
      }
      String text = node.get(2).isString() ? node.get(2).stringValue() : null;
      runs.add(
          new SharedText.Run(
              node.get(0).longValue(),
              node.get(1).intValue(),
              text == null ? node.get(2).intValue() : text.length(),
              text,
              marks));
    }
    return SharedText.of(runs);
  }
}
