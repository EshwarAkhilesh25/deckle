package com.eshwarakhilesh.deckle.lab;

import com.eshwarakhilesh.deckle.accounts.AccountService;
import com.eshwarakhilesh.deckle.text.Id;
import com.eshwarakhilesh.deckle.text.Op;
import com.eshwarakhilesh.deckle.text.SharedText;
import com.eshwarakhilesh.deckle.text.Span;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A crowd that writes in one document at the same time, through the same connections as everybody
 * else. Afterwards all their copies are compared, and every change is looked up in the database.
 */
class Robots {
  record Report(
      boolean running, int robots, int edits, int reconnects, double seconds, double p50, double p99,
      Integer identical, Long lost, String fingerprint, String problem) {}

  private static final int PASSWORD_LENGTH = 24;
  private static final String[] WORDS =
      ("the quick river carries paper boats past quiet mills while bright lanterns drift over cold "
              + "water and every small letter finds its place between the others without a sound")
          .split(" ");

  private final Cluster cluster;
  private final UUID document;
  private final int count;
  private final Map<Long, long[]> open = new ConcurrentHashMap<>();
  private final List<Double> delays = java.util.Collections.synchronizedList(new ArrayList<>());
  private final AtomicInteger edits = new AtomicInteger(), reconnects = new AtomicInteger();
  private volatile Report report;
  private long started;

  Robots(Cluster cluster, UUID document, int count) {
    this.cluster = cluster;
    this.document = document;
    this.count = count;
    report = new Report(true, count, 0, 0, 0, 0, 0, null, null, null, null);
  }

  Report report() {
    return report.running() ? describe(true, null, null, null, null) : report;
  }

  private Report describe(boolean running, Integer identical, Long lost, String print, String problem) {
    double[] sorted;
    synchronized (delays) {
      sorted = delays.stream().mapToDouble(d -> d).sorted().toArray();
    }
    double p50 = sorted.length == 0 ? 0 : sorted[sorted.length / 2];
    double p99 = sorted.length == 0 ? 0 : sorted[(int) (sorted.length * 0.99)];
    double seconds = started == 0 ? 0 : (System.nanoTime() - started) / 1e9;
    return new Report(running, count, edits.get(), reconnects.get(), Math.min(seconds, running ? 1e9 : finished), p50, p99, identical, lost, print, problem);
  }

  private double finished;

  void run() {
    List<Browser> crowd = new ArrayList<>();
    try {
      List<Browser> accounts = accounts(Math.min(count, 10));
      for (int i = 0; i < count; i++) {
        Browser robot = accounts.get(i % accounts.size()).tab(cluster.url());
        crowd.add(robot);
        robot.onChange = this::arrived;
        robot.open(document);
      }
      started = System.nanoTime();
      long end = started + 10_000_000_000L;
      try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
        for (int i = 0; i < count; i++) {
          Browser robot = crowd.get(i);
          SplittableRandom random = new SplittableRandom(System.nanoTime() + i);
          threads.submit(() -> write(robot, random, end));
        }
      }
      finished = (System.nanoTime() - started) / 1e9;
      crowd.forEach(robot -> robot.waitFor(robot::settled, "all receipts"));
      report = compare(crowd);
    } catch (RuntimeException | Error e) {
      report = describe(false, null, null, null, "The robots had to stop: " + e.getMessage());
    } finally {
      crowd.forEach(Browser::close);
    }
  }

  private Report compare(List<Browser> crowd) {
    JdbcClient jdbc = cluster.bean(JdbcClient.class);
    long stored =
        jdbc.sql("select count(*) from changes where document_id = :document and site in (:sites)")
            .param("document", document)
            .param("sites", crowd.stream().map(robot -> robot.site).toList())
            .query(Long.class)
            .single();
    // People may still be typing, so everybody is compared at the same change.
    for (int attempt = 0; attempt < 40; attempt++) {
      long last = crowd.stream().mapToLong(robot -> robot.seq).max().orElseThrow();
      crowd.forEach(robot -> robot.waitFor(() -> robot.seq >= last, "the last change"));
      List<String> prints = crowd.stream().map(Browser::fingerprint).toList();
      int same = (int) prints.stream().filter(prints.getFirst()::equals).count();
      if (same == count || attempt == 39) {
        return describe(false, same, edits.get() - stored, prints.getFirst(), null);
      }
      pause(100);
    }
    throw new IllegalStateException();
  }

  private List<Browser> accounts(int number) {
    AccountService service = cluster.bean(AccountService.class);
    JdbcClient jdbc = cluster.bean(JdbcClient.class);
    String password = UUID.randomUUID().toString().substring(0, PASSWORD_LENGTH);
    List<Browser> robots = new ArrayList<>();
    for (int i = 1; i <= number; i++) {
      String email = "robot-" + i + "-" + UUID.randomUUID() + "@example.com";
      var account = service.register(email, "Robot " + i, password);
      jdbc.sql("insert into members (document_id, account_id, role) values (?, ?, 'EDITOR')").params(document, account.id()).update();
      robots.add(new Browser(cluster.url()).signIn(email, password));
    }
    return robots;
  }

  /** Types letter by letter, sometimes deletes or formats, and reconnects when a server dies. */
  private Void write(Browser robot, SplittableRandom random, long end) {
    long original = 0;
    Id cursor = null;
    while (System.nanoTime() < end) {
      if (!robot.connected()) {
        pause(100 + random.nextInt(300));
        try {
          robot.connect();
          reconnects.incrementAndGet();
          robot.waitFor(() -> robot.connected(), "a welcome");
        } catch (RuntimeException e) {
          continue;
        }
      }
      for (String word = WORDS[random.nextInt(WORDS.length)] + (random.nextInt(9) == 0 ? "\n" : " "); !word.isEmpty(); word = word.substring(1)) {
        String letter = word.substring(0, 1);
        Id after = cursor;
        Id[] typed = new Id[1];
        send(robot, text -> {
          Id place = after != null ? after : beforeEnd(text);
          typed[0] = new Id(text.clock() + 1, robot.site);
          return List.of(new Op.Insert(typed[0], place, letter, Map.of()));
        });
        if (original++ == 0) {
          robot.cursor(typed[0], typed[0]);
        }
        cursor = typed[0];
        pause(40 + random.nextInt(90));
      }
      Id here = cursor;
      robot.cursor(here, here);
      if (random.nextInt(5) == 0) {
        send(robot, text -> List.of(new Op.Format(new Id(text.clock() + 1, robot.site), List.of(new Span(here.counter(), here.site(), 1)), Map.of("bold", true))));
      } else if (random.nextInt(4) == 0) {
        send(robot, text -> List.of(new Op.Delete(List.of(new Span(here.counter(), here.site(), 1)))));
      }
      if (random.nextInt(3) == 0) {
        // Jump right behind somebody else's last letter, where they are still typing.
        synchronized (robot) {
          cursor = beforeEnd(robot.text);
        }
      }
    }
    return null;
  }

  private static Id beforeEnd(SharedText text) {
    List<Span> visible = text.visible();
    if (visible.size() < 2) {
      return null;
    }
    Span last = visible.get(visible.size() - 2);
    return new Id(last.counter() + last.length() - 1, last.site());
  }

  private void send(Browser robot, java.util.function.Function<SharedText, List<Op>> edit) {
    synchronized (robot) {
      long n = robot.edit(edit);
      open.put(key(robot.site, n), new long[] {System.nanoTime(), count});
    }
    edits.incrementAndGet();
  }

  /** Measures how long it takes until the last robot has seen a change. */
  private void arrived(int site, long n) {
    long[] entry = open.get(key(site, n));
    if (entry == null) {
      return;
    }
    synchronized (entry) {
      if (--entry[1] == 0) {
        open.remove(key(site, n));
        delays.add((System.nanoTime() - entry[0]) / 1e6);
      }
    }
  }

  private static long key(int site, long n) {
    return ((long) site << 40) + n;
  }

  private static void pause(long milliseconds) {
    try {
      Thread.sleep(milliseconds);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
