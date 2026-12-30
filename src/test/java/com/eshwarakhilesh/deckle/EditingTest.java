package com.eshwarakhilesh.deckle;

import static org.assertj.core.api.Assertions.assertThat;

import com.eshwarakhilesh.deckle.lab.Browser;
import com.eshwarakhilesh.deckle.lab.Cluster;
import com.eshwarakhilesh.deckle.text.Id;
import com.eshwarakhilesh.deckle.text.Op;
import com.eshwarakhilesh.deckle.text.SharedText;
import com.eshwarakhilesh.deckle.text.Span;
import com.eshwarakhilesh.deckle.text.TextJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** Real servers, a real database and real connections. Nothing in here is mocked. */
class EditingTest {
  private static Cluster cluster;
  private static Browser asha, ravi;

  @BeforeAll
  static void start() throws Exception {
    cluster = new Cluster(3, 0, "--deckle.max-document-size=40000", "--deckle.snapshot-every=50");
    asha = new Browser(cluster.url()).register("Asha");
    ravi = new Browser(cluster.url()).register("Ravi");
  }

  @AfterAll
  static void stop() throws Exception {
    cluster.close();
  }

  private static UUID shared(String title) {
    UUID document = asha.create(title);
    asha.invite(document, "Ravi", "EDITOR");
    return document;
  }

  @Test
  void peopleOnDifferentServersSeeEachOthersChanges() {
    UUID document = shared("Two servers");
    try (Browser a = asha.tab(cluster.url(0)).open(document);
        Browser r = ravi.tab(cluster.url(1)).open(document)) {
      assertThat(a.server).isEqualTo("server-1");
      assertThat(r.server).isEqualTo("server-2");
      a.type("Hello Ravi", null);
      r.waitFor(() -> r.text.toString().equals("Hello Ravi\n"), "the greeting");
      r.type("Dear reader. ", null);
      a.waitFor(() -> a.text.toString().startsWith("Dear reader. Hello"), "the answer");
      assertSame(document, List.of(a, r));
    }
  }

  @Test
  void manyPeopleEditingTheSamePlaceEndUpWithTheSameDocument() throws Exception {
    UUID document = shared("Chaos");
    List<Browser> tabs = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      tabs.add((i % 2 == 0 ? asha : ravi).tab(cluster.url(i % 3)).open(document));
    }
    try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < tabs.size(); i++) {
        Browser tab = tabs.get(i);
        SplittableRandom random = new SplittableRandom(i);
        people.submit(() -> {
          for (int n = 0; n < 60; n++) {
            randomEdit(tab, random);
            Thread.sleep(random.nextInt(12));
          }
          return null;
        });
      }
    }
    assertSame(document, tabs);
    assertThat(tabs.getFirst().seq).isEqualTo(480);
    tabs.forEach(Browser::close);
  }

  /** The most important promise: once typed, never lost, even if a server dies meanwhile. */
  @Test
  void nothingIsLostWhenAServerCrashes() throws Exception {
    UUID document = shared("Crash");
    List<Browser> tabs = new ArrayList<>();
    for (int i = 0; i < 9; i++) {
      tabs.add((i % 2 == 0 ? asha : ravi).tab(cluster.url()).open(document));
    }
    long onVictim = tabs.stream().filter(tab -> tab.server.equals("server-3")).count();
    assertThat(onVictim).isPositive();
    AtomicBoolean typing = new AtomicBoolean(true), done = new AtomicBoolean();
    List<String> words = java.util.Collections.synchronizedList(new ArrayList<>());
    try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < tabs.size(); i++) {
        Browser tab = tabs.get(i);
        int person = i;
        people.submit(() -> {
          for (int n = 0; typing.get(); n++) {
            String word = "<" + person + "." + n + ">";
            words.add(word);
            tab.type(word, null);
            Thread.sleep(8);
          }
          return null;
        });
        // Like a real browser, everybody reconnects whenever it is necessary.
        people.submit(() -> {
          while (!done.get()) {
            Thread.sleep(20);
            if (!tab.connected()) {
              try {
                tab.connect();
                Thread.sleep(200);
              } catch (RuntimeException e) {
                Thread.sleep(50);
              }
            }
          }
          return null;
        });
      }
      try {
        Thread.sleep(400);
        cluster.crash(2);
        Thread.sleep(400);
        typing.set(false);
        assertSame(document, tabs);
      } finally {
        // The block around this one waits until everybody has stopped.
        typing.set(false);
        done.set(true);
      }
    } finally {
      cluster.start(2);
    }
    String text = tabs.getFirst().text.toString();
    assertThat(words).hasSizeGreaterThan(300).allSatisfy(
        word -> assertThat(text.split(java.util.regex.Pattern.quote(word), -1)).as(word).hasSize(2));
    assertThat(tabs).noneMatch(tab -> tab.server.equals("server-3"));
    tabs.forEach(Browser::close);
  }

  @Test
  void aChangeSentTwiceCountsOnce() {
    UUID document = shared("Twice");
    try (Browser a = asha.tab(cluster.url(0)).open(document);
        Browser again = asha.tab(cluster.url(1)).open(document)) {
      List<Op> ops = List.of(new Op.Insert(new Id(2, a.site), null, "once", Map.of()));
      a.edit(text -> ops);
      a.waitFor(a::settled, "the receipt");
      a.submitAgain(a.site, 1, ops);
      again.submitAgain(a.site, 1, ops);
      a.type("!", new Id(5, a.site));
      assertSame(document, List.of(a, again));
      assertThat(a.text.toString()).isEqualTo("once!\n");
      assertThat(a.seq).isEqualTo(2);
    }
  }

  /** What a closed tab couldn't send is kept in the browser and sent by the next tab. */
  @Test
  void aNewTabCanDeliverTheWorkOfAClosedOne() {
    UUID document = shared("Rescue");
    Browser closed = asha.tab(cluster.url(0)).open(document);
    closed.close();
    try (Browser next = asha.tab(cluster.url(1)).open(document);
        Browser stranger = ravi.tab(cluster.url(1)).open(document)) {
      List<Op> work = List.of(new Op.Insert(new Id(2, closed.site), null, "from offline", Map.of()));
      next.submitAgain(closed.site, 1, work);
      next.waitFor(() -> next.text.toString().equals("from offline\n"), "the rescued text");
      stranger.submitAgain(closed.site, 2, List.of(new Op.Delete(List.of(new Span(2, closed.site, 1)))));
      stranger.waitFor(() -> stranger.refused != null, "a refusal");
      assertThat(stranger.refused).isEqualTo("malformed");
    }
  }

  @Test
  void aForgedChangeIsRefusedWithoutDisturbingOthers() {
    UUID document = shared("Forged");
    try (Browser a = asha.tab(cluster.url(0)).open(document);
        Browser bad = ravi.tab(cluster.url(0)).open(document)) {
      a.type("safe", null);
      bad.waitFor(() -> bad.text.toString().equals("safe\n"), "the text");
      String[] forged = {
        "{\"t\":\"change\",\"site\":%d,\"n\":1,\"ops\":[{\"i\":[90,%d],\"t\":\"x\"}]}".formatted(bad.site, a.site),
      };
      bad.raw(forged[0]);
      a.type("still ", null);
      bad.waitFor(() -> bad.refused != null, "a refusal");
      a.waitFor(a::settled, "the receipt");
      assertThat(a.text.toString()).isEqualTo("still safe\n");
      assertThat(a.connected()).isTrue();
      assertSame(document, List.of(a));
    }
  }

  @Test
  void readersCanWatchButNotWrite() {
    UUID document = asha.create("Read only");
    asha.invite(document, "Ravi", "VIEWER");
    try (Browser a = asha.tab(cluster.url(0)).open(document);
        Browser r = ravi.tab(cluster.url(1)).open(document)) {
      assertThat(r.role).isEqualTo("VIEWER");
      a.type("Look", null);
      r.waitFor(() -> r.text.toString().equals("Look\n"), "the text");
      r.type("My words", null);
      r.waitFor(() -> r.refused != null, "a refusal");
      assertThat(r.refused).isEqualTo("read-only");
      assertThat(a.text.toString()).isEqualTo("Look\n");
    }
  }

  @Test
  void changedRightsWorkAtOnceOnAllServers() {
    UUID document = shared("Rights");
    try (Browser r = ravi.tab(cluster.url(2)).open(document)) {
      asha.invite(document, "Ravi", "VIEWER");
      r.waitFor(() -> r.role.equals("VIEWER"), "the new role");
      String account = r.json("GET", "/api/session", null).get("id").stringValue();
      asha.json("DELETE", "/api/documents/" + document + "/people/" + account, null);
      r.waitFor(() -> "no-access".equals(r.refused), "the end of access");
      assertThat(ravi.call("GET", "/api/documents/" + document + "/changes", null).statusCode()).isEqualTo(404);
    }
  }

  @Test
  void peopleSeeWhoIsThereAcrossServers() {
    UUID document = shared("Presence");
    try (Browser a = asha.tab(cluster.url(0)).open(document)) {
      a.type("Some text", null);
      Browser r = ravi.tab(cluster.url(1)).open(document);
      a.waitFor(() -> a.people.containsKey(r.site), "Ravi");
      r.waitFor(() -> r.people.containsKey(a.site), "Asha");
      assertThat(a.people.get(r.site).get("name").stringValue()).isEqualTo("Ravi");
      assertThat(a.people.get(r.site).get("color")).isNotEqualTo(r.people.get(a.site).get("color"));
      r.cursor(new Id(3, a.site), new Id(5, a.site));
      a.waitFor(() -> a.people.get(r.site).at("/to/0").asInt(0) == 5, "Ravi's cursor");
      r.close();
      a.waitFor(() -> !a.people.containsKey(r.site), "Ravi's leaving");
    }
  }

  @Test
  void aDocumentReopensFromItsLastCopyAndTheChangesAfterIt() {
    UUID document = shared("Snapshots");
    try (Browser a = asha.tab(cluster.url(0)).open(document)) {
      SplittableRandom random = new SplittableRandom(3);
      for (int i = 0; i < 130; i++) {
        randomEdit(a, random);
      }
      a.waitFor(a::settled, "all receipts");
      JdbcClient jdbc = cluster.bean(JdbcClient.class);
      List<Long> copies = jdbc.sql("select seq from snapshots where document_id = :id order by seq").param("id", document).query(Long.class).list();
      assertThat(copies).isNotEmpty();
      assertThat(copies.getLast()).isGreaterThanOrEqualTo(50).isLessThanOrEqualTo(130);
      try (Browser fresh = ravi.tab(cluster.url(2)).open(document)) {
        assertSame(document, List.of(a, fresh));
      }
    }
  }

  @Test
  void theHistoryReplaysToExactlyTheCurrentDocument() {
    UUID document = shared("History");
    try (Browser a = asha.tab(cluster.url(0)).open(document);
        Browser r = ravi.tab(cluster.url(1)).open(document)) {
      SplittableRandom random = new SplittableRandom(9);
      for (int i = 0; i < 40; i++) {
        randomEdit(a, random);
        randomEdit(r, random);
      }
      assertSame(document, List.of(a, r));
      SharedText replay = new SharedText();
      for (JsonNode change : a.json("GET", "/api/documents/" + document + "/changes", null)) {
        TextJson.readOps(change.get("ops")).forEach(replay::apply);
      }
      assertThat(replay.fingerprint()).isEqualTo(a.fingerprint());
      JsonNode sessions = a.json("GET", "/api/documents/" + document + "/sessions", null);
      assertThat(sessions).hasSize(1);
      assertThat(sessions.at("/0/people").toString()).isEqualTo("[\"Asha\",\"Ravi\"]");
      assertThat(sessions.at("/0/lastSeq").longValue()).isEqualTo(80);
    }
  }

  /** A forgotten connection is invisible at first and stops the whole server minutes later. */
  @Test
  void databaseConnectionsAreAlwaysGivenBack() throws Exception {
    UUID document = shared("Connections");
    for (int i = 0; i < 20; i++) {
      try (Browser tab = asha.tab(cluster.url(0)).open(document)) {
        tab.drop();
        tab.connect();
        tab.waitFor(tab::settled, "a welcome");
      }
    }
    Thread.sleep(2500); // long enough for the regular look for missed changes
    var pool = cluster.bean(com.zaxxer.hikari.HikariDataSource.class).getHikariPoolMXBean();
    for (int i = 0; pool.getActiveConnections() > 0 && i < 100; i++) {
      Thread.sleep(10);
    }
    assertThat(pool.getActiveConnections()).isZero();
  }

  @Test
  void aFullDocumentAcceptsNoMoreText() {
    UUID document = shared("Full");
    try (Browser a = asha.tab(cluster.url(0)).open(document)) {
      a.type("x".repeat(20_000), null);
      a.type("x".repeat(19_000), null);
      a.waitFor(a::settled, "the receipts");
      a.type("x".repeat(5_000), null);
      a.waitFor(() -> a.refused != null, "a refusal");
      assertThat(a.refused).isEqualTo("full");
    }
    try (Browser again = asha.tab(cluster.url(0)).open(document)) {
      assertThat(again.text.size()).isEqualTo(39_001);
    }
  }

  static void randomEdit(Browser tab, SplittableRandom random) {
    tab.edit(text -> {
      // Works out the edit on a copy, because the browser applies it itself.
      SharedText copy = TextJson.readState(TextJson.writeState(text));
      return List.of(new RandomWriter(tab.site, copy, random).edit());
    });
  }

  /** Everybody has the same document, and so does somebody who opens it only now. */
  static void assertSame(UUID document, List<Browser> tabs) {
    tabs.forEach(tab -> tab.waitFor(tab::settled, "all receipts"));
    long last = tabs.stream().mapToLong(tab -> tab.seq).max().orElseThrow();
    tabs.forEach(tab -> tab.waitFor(() -> tab.seq >= last, "the last change"));
    try (Browser fresh = asha == null ? null : asha.tab(cluster.url()).open(document)) {
      for (Browser tab : tabs) {
        assertThat(tab.notices).noneMatch(notice -> notice.startsWith("error"));
        assertThat(tab.fingerprint()).isEqualTo(tabs.getFirst().fingerprint());
        if (fresh != null) {
          assertThat(tab.fingerprint()).isEqualTo(fresh.fingerprint());
        }
      }
    }
  }
}
