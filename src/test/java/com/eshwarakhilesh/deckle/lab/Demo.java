package com.eshwarakhilesh.deckle.lab;

import com.eshwarakhilesh.deckle.accounts.AccountService;
import com.eshwarakhilesh.deckle.text.Id;
import com.eshwarakhilesh.deckle.text.Op;
import com.eshwarakhilesh.deckle.text.SharedText;
import com.eshwarakhilesh.deckle.text.Span;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Three servers, a load balancer and a database on your own machine, with nothing installed but a
 * JDK: {@code ./gradlew bootTestRun}, or run-demo.bat on Windows. All data is temporary.
 */
public class Demo {
  private static final String PASSWORD = "demo-password";

  public static void main(String[] args) throws Exception {
    System.out.printf("%n  Starting three servers...%n");
    Cluster cluster = new Cluster(3, freePort(), "--deckle.lab=true");
    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
      try {
        cluster.close();
      } catch (IOException e) {
        // We are leaving anyway.
      }
    }));
    write(cluster);
    System.out.printf(
        "%n  Deckle is running at %s%n%n  Sign in as eshwar@example.com or akhilesh@example.com%n"
            + "  Password: %s%n%n",
        cluster.url(), PASSWORD);
    if (System.getProperty("os.name").startsWith("Windows")) {
      new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", cluster.url()).start();
    }
    Thread.currentThread().join();
  }

  /** 8090, or any free port if something else is already using it. */
  private static int freePort() {
    // Windows treats "only this computer" and "every network" as separate, so both are tried.
    try {
      new ServerSocket(8090, 1, InetAddress.getLoopbackAddress()).close();
      new ServerSocket(8090).close();
      return 8090;
    } catch (IOException e) {
      return 0;
    }
  }

  private static void write(Cluster cluster) {
    AccountService accounts = cluster.bean(AccountService.class);
    accounts.register("eshwar@example.com", "Eshwar", PASSWORD);
    accounts.register("akhilesh@example.com", "Akhilesh", PASSWORD);
    try (Browser eshwar = new Browser(cluster.url()).signIn("eshwar@example.com", PASSWORD);
        Browser akhilesh = new Browser(cluster.url()).signIn("akhilesh@example.com", PASSWORD)) {
      UUID notes = eshwar.create("Reading group, June");
      try (Browser tab = eshwar.tab(cluster.url()).open(notes)) {
        type(tab, "We meet on the second Thursday, at six, in the room above the bakery.\n\nThis month: one short story each, no longer than ten pages. Bring a copy for everyone.", 12);
      }
      akhilesh.invite(akhilesh.create("Packing list"), "Eshwar", "VIEWER");
      UUID plan = eshwar.create("How we built the boat");
      eshwar.invite(plan, "Akhilesh", "EDITOR");
      try (Browser a = eshwar.tab(cluster.url()).open(plan);
          Browser r = akhilesh.tab(cluster.url()).open(plan)) {
        type(a, "How we built the boat\n", 3);
        block(a, "How we built the boat", Map.of("header", 1));
        type(a, "It started with a drawing on the back of a train ticket. Neither of us had ever built anything larger than a shelf.\n", 4);
        both(a, r);
        type(r, "What we had\n", 3);
        block(r, "What we had", Map.of("header", 2));
        type(r, "Eleven planks of cedar\nA borrowed workshop, free until October\nMy uncle's advice, which was mostly wrong\n", 4);
        for (String item : List.of("Eleven planks", "A borrowed", "My uncle")) {
          block(r, item, Map.of("list", "bullet"));
        }
        both(a, r);
        type(a, "The first launch\n", 3);
        block(a, "The first launch", Map.of("header", 2));
        type(a, "On a grey morning in September we carried it down to the lake. It floated for about four minutes.\n", 4);
        both(a, r);
        style(r, "four minutes", Map.of("bold", true));
        type(r, "We called those four minutes a success and went to find a bucket.", 4);
        block(r, "We called those", Map.of("blockquote", true));
        both(a, r);
        List<Id> quote = ids(a.text, "mostly wrong");
        a.json("POST", "/api/documents/" + plan + "/comments", Map.of(
            "body", "He will read this, you know.", "quote", "mostly wrong",
            "from", Map.of("counter", quote.getFirst().counter(), "site", quote.getFirst().site()),
            "to", Map.of("counter", quote.getLast().counter(), "site", quote.getLast().site())));
        String comment = r.json("GET", "/api/documents/" + plan + "/comments", null).at("/0/id").stringValue();
        r.json("POST", "/api/documents/" + plan + "/comments/" + comment + "/replies", Map.of("body", "He was proud of it when I told him."));
      }
    }
  }

  private static void both(Browser a, Browser r) {
    a.waitFor(a::settled, "Eshwar's receipts");
    r.waitFor(r::settled, "Akhilesh's receipts");
    long last = Math.max(a.seq, r.seq);
    a.waitFor(() -> a.seq >= last, "Akhilesh's changes");
    r.waitFor(() -> r.seq >= last, "Eshwar's changes");
  }

  private static void type(Browser tab, String content, int letters) {
    for (int from = 0; from < content.length(); from += letters) {
      String part = content.substring(from, Math.min(content.length(), from + letters));
      List<Id> all = all(tab.text);
      tab.type(part, all.size() < 2 ? null : all.get(all.size() - 2));
      pause(12);
    }
  }

  /** Formats the line that contains these words. A line keeps its format in its line break. */
  private static void block(Browser tab, String words, Map<String, Object> marks) {
    String text = tab.text.toString();
    Id end = all(tab.text).get(text.indexOf('\n', text.indexOf(words)));
    format(tab, List.of(end), marks);
  }

  private static void style(Browser tab, String words, Map<String, Object> marks) {
    format(tab, ids(tab.text, words), marks);
  }

  private static void format(Browser tab, List<Id> ids, Map<String, Object> marks) {
    List<Span> spans = ids.stream().map(id -> new Span(id.counter(), id.site(), 1)).toList();
    tab.edit(text -> List.of(new Op.Format(new Id(text.clock() + 1, tab.site), spans, marks)));
  }

  private static List<Id> ids(SharedText text, String words) {
    int from = text.toString().indexOf(words);
    return all(text).subList(from, from + words.length());
  }

  private static List<Id> all(SharedText text) {
    return text.visible().stream()
        .flatMap(span -> java.util.stream.IntStream.range(0, span.length()).mapToObj(i -> new Id(span.counter() + i, span.site())))
        .toList();
  }

  private static void pause(long milliseconds) {
    try {
      Thread.sleep(milliseconds);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
