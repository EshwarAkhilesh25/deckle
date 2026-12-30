package com.eshwarakhilesh.deckle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.eshwarakhilesh.deckle.text.Id;
import com.eshwarakhilesh.deckle.text.Op;
import com.eshwarakhilesh.deckle.text.SharedText;
import com.eshwarakhilesh.deckle.text.Span;
import com.eshwarakhilesh.deckle.text.TextJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class SharedTextTest {
  private static final Path CASES = Path.of("web/src/engine/cases.json");

  @Test
  void twoPeopleTypingAtTheSamePlaceKeepTheirWordsWhole() {
    RandomWriter asha = writer(1), ravi = writer(2);
    List<Op> hers = new ArrayList<>(), his = new ArrayList<>();
    type(asha, "hello", hers);
    type(ravi, "world", his);
    hers.forEach(ravi.text::apply);
    his.forEach(asha.text::apply);
    assertThat(asha.text.toString()).isEqualTo(ravi.text.toString()).isEqualTo("worldhello\n");
  }

  @Test
  void typingInsideTextThatSomebodyDeletesSurvives() {
    RandomWriter asha = writer(1);
    Op text = asha.insert(null, "abcdef", Map.of());
    RandomWriter ravi = writer(2);
    ravi.text.apply(text);
    Op deletion = new Op.Delete(List.of(new Span(2, 1, 6)));
    asha.text.apply(deletion);
    Op insertion = ravi.insert(new Id(4, 1), "X", Map.of());
    asha.text.apply(insertion);
    ravi.text.apply(deletion);
    assertThat(asha.text.toString()).isEqualTo("X\n").isEqualTo(ravi.text.toString());
    assertThat(asha.text.fingerprint()).isEqualTo(ravi.text.fingerprint());
  }

  @Test
  void theLaterFormattingWinsEverywhere() {
    RandomWriter asha = writer(1), ravi = writer(2);
    Op text = asha.insert(null, "title", Map.of());
    ravi.text.apply(text);
    List<Span> all = List.of(new Span(2, 1, 5));
    Op big = new Op.Format(new Id(7, 1), all, Map.of("header", 1));
    Op small = new Op.Format(new Id(7, 2), all, Map.of("header", 3));
    asha.text.apply(big);
    asha.text.apply(small);
    ravi.text.apply(small);
    ravi.text.apply(big);
    assertThat(TextJson.writeState(asha.text)).isEqualTo(TextJson.writeState(ravi.text));
    assertThat(TextJson.writeState(asha.text).toString()).contains("\"header\":[3,7,2]");
  }

  /** The central promise, tried 1,500 times: any delivery order leads to the same document. */
  @Test
  void copiesAlwaysEndUpIdentical() {
    for (int seed = 0; seed < 1500; seed++) {
      SplittableRandom random = new SplittableRandom(seed);
      int people = 2 + random.nextInt(4);
      Exchange exchange = new Exchange(people, random);
      for (int step = 0; step < 60; step++) {
        exchange.step();
      }
      exchange.deliverAll();
      String expected = exchange.writers.getFirst().text.fingerprint();
      for (RandomWriter writer : exchange.writers) {
        assertThat(writer.text.fingerprint()).as("seed %d", seed).isEqualTo(expected);
        assertThat(TextJson.writeState(writer.text))
            .as("seed %d", seed)
            .isEqualTo(TextJson.writeState(exchange.writers.getFirst().text));
      }
    }
  }

  @Test
  void applyingEverythingTwiceChangesNothing() {
    Exchange exchange = new Exchange(3, new SplittableRandom(7));
    for (int step = 0; step < 200; step++) {
      exchange.step();
    }
    exchange.deliverAll();
    SharedText text = exchange.writers.getFirst().text;
    String before = text.fingerprint();
    exchange.logs.forEach(log -> log.forEach(text::apply));
    assertThat(text.fingerprint()).isEqualTo(before);
  }

  @Test
  void aSavedDocumentContinuesWhereItStopped() {
    Exchange exchange = new Exchange(3, new SplittableRandom(11));
    for (int step = 0; step < 100; step++) {
      exchange.step();
    }
    exchange.deliverAll();
    RandomWriter original = exchange.writers.getFirst();
    SharedText loaded = TextJson.readState(TextJson.MAPPER.readTree(TextJson.write(TextJson.writeState(original.text))));
    assertThat(loaded.fingerprint()).isEqualTo(original.text.fingerprint());
    assertThat(loaded.clock()).isEqualTo(original.text.clock());
    for (int i = 0; i < 50; i++) {
      loaded.apply(original.edit());
    }
    assertThat(loaded.fingerprint()).isEqualTo(original.text.fingerprint());
  }

  @Test
  void refusesOperationsThatDontFitTheDocument() {
    SharedText text = new SharedText();
    text.apply(new Op.Insert(new Id(2, 1), null, "abc", Map.of()));
    refused(text, new Op.Insert(new Id(9, 2), null, "x", Map.of()), "another writer");
    refused(text, new Op.Insert(new Id(4, 1), null, "x", Map.of()), "not new");
    refused(text, new Op.Insert(new Id(9, 1), new Id(8, 3), "x", Map.of()), "doesn't exist");
    refused(text, new Op.Insert(new Id(9, 1), Id.END, "x", Map.of()), "final line break");
    refused(text, new Op.Delete(List.of(new Span(3, 1, 3))), "doesn't exist");
    assertThat(text.toString()).isEqualTo("abc\n");
  }

  @Test
  void refusesMalformedJson() {
    for (String json :
        List.of(
            "[]",
            "[{\"i\":[2],\"t\":\"x\"}]",
            "[{\"i\":[-2,1],\"t\":\"x\"}]",
            "[{\"i\":[2,1],\"t\":5}]",
            "[{\"d\":[[2,1,0]]}]",
            "[{\"i\":[2,1],\"t\":\"x\",\"m\":{\"onclick\":\"x\"}}]",
            "[{\"i\":[2,1],\"t\":\"x\",\"m\":{\"link\":\"javascript:alert(1)\"}}]",
            "[{\"i\":[2,1],\"t\":\"x\",\"m\":{\"header\":9}}]")) {
      assertThatIllegalArgumentException()
          .as(json)
          .isThrownBy(() -> TextJson.readOps(TextJson.MAPPER.readTree(json)));
    }
  }

  @Test
  void theFinalLineBreakCantBeDeleted() {
    SharedText text = new SharedText();
    text.apply(new Op.Delete(List.of(new Span(1, 0, 1))));
    assertThat(text.toString()).isEqualTo("\n");
  }

  /**
   * The browser has its own copy of the algorithm. Both read the same recorded cases, so a
   * difference between them fails a test. Run with {@code -Dcases=write} to record new ones.
   */
  @Test
  void agreesWithTheBrowser() throws Exception {
    if ("write".equals(System.getProperty("cases"))) {
      writeCases();
    }
    int count = 0;
    for (JsonNode example : TextJson.MAPPER.readTree(Files.readString(CASES))) {
      SharedText text = new SharedText();
      TextJson.readOps(example.get("ops")).forEach(text::apply);
      assertThat(TextJson.write(TextJson.writeState(text))).isEqualTo(TextJson.write(example.get("state")));
      assertThat(text.fingerprint()).isEqualTo(example.get("fingerprint").stringValue());
      count++;
    }
    assertThat(count).isEqualTo(40);
  }

  private static void writeCases() throws Exception {
    ArrayNode cases = TextJson.MAPPER.createArrayNode();
    for (int seed = 0; seed < 40; seed++) {
      Exchange exchange = new Exchange(2 + seed % 3, new SplittableRandom(5000 + seed));
      for (int step = 0; step < 45; step++) {
        exchange.step();
      }
      exchange.deliverAll();
      ObjectNode example = cases.addObject();
      example.set("ops", TextJson.writeOps(exchange.arrivals.getFirst()));
      SharedText text = exchange.writers.getFirst().text;
      example.set("state", TextJson.writeState(text));
      example.put("fingerprint", text.fingerprint());
    }
    Files.writeString(CASES, TextJson.write(cases) + "\n");
  }

  private static void refused(SharedText text, Op op, String reason) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> text.check(op, 1))
        .withMessageContaining(reason);
  }

  private static RandomWriter writer(int site) {
    return new RandomWriter(site, new SharedText(), new SplittableRandom(site));
  }

  private static void type(RandomWriter writer, String word, List<Op> log) {
    Id after = null;
    for (char letter : word.toCharArray()) {
      Op.Insert op = (Op.Insert) writer.insert(after, String.valueOf(letter), Map.of());
      after = op.id();
      log.add(op);
    }
  }

  /** People who edit at the same time and hear from each other late and in different orders. */
  static class Exchange {
    final List<RandomWriter> writers = new ArrayList<>();
    final List<List<Op>> logs = new ArrayList<>();
    final List<List<Op>> arrivals = new ArrayList<>();
    private final List<List<int[]>> needs = new ArrayList<>();
    private final int[][] seen;
    private final SplittableRandom random;

    Exchange(int people, SplittableRandom random) {
      this.random = random;
      seen = new int[people][people];
      for (int i = 0; i < people; i++) {
        writers.add(new RandomWriter(i + 1, new SharedText(), random.split()));
        logs.add(new ArrayList<>());
        arrivals.add(new ArrayList<>());
        needs.add(new ArrayList<>());
      }
    }

    void step() {
      int person = random.nextInt(writers.size());
      if (random.nextInt(3) > 0) {
        // Remember what this edit builds on: it may only be delivered after that.
        needs.get(person).add(seen[person].clone());
        Op op = writers.get(person).edit();
        logs.get(person).add(op);
        arrivals.get(person).add(op);
        seen[person][person]++;
      } else {
        deliver(person, random.nextInt(writers.size()));
      }
    }

    private boolean deliver(int to, int from) {
      int next = seen[to][from];
      if (to == from || next >= logs.get(from).size()) {
        return false;
      }
      int[] needed = needs.get(from).get(next);
      for (int i = 0; i < needed.length; i++) {
        if (i != from && seen[to][i] < needed[i]) {
          return false;
        }
      }
      Op op = logs.get(from).get(next);
      writers.get(to).text.apply(op);
      arrivals.get(to).add(op);
      seen[to][from]++;
      return true;
    }

    void deliverAll() {
      for (boolean moved = true; moved; ) {
        moved = false;
        for (int to = 0; to < writers.size(); to++) {
          for (int from = 0; from < writers.size(); from++) {
            moved |= deliver(to, from);
          }
        }
      }
    }
  }
}
