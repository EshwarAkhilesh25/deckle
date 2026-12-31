package com.eshwarakhilesh.deckle.lab;

import com.eshwarakhilesh.deckle.text.Id;
import com.eshwarakhilesh.deckle.text.Op;
import com.eshwarakhilesh.deckle.text.SharedText;
import com.eshwarakhilesh.deckle.text.TextJson;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.BiConsumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Stands in for a person with a browser: signs in, opens a document, types, loses connection. */
public class Browser implements AutoCloseable {
  private record Pending(long n, List<Op> ops) {}

  public final String base;
  private final HttpClient http;
  private final CookieManager cookies;

  // The open document, as far as this browser knows.
  public volatile SharedText text;
  public volatile int site = -1;
  public volatile long seq = -1;
  public volatile String role;
  public volatile String server;
  public volatile String refused;
  public volatile String title;
  public volatile JsonNode check;
  public final Map<Integer, JsonNode> people = new HashMap<>();
  public final List<String> notices = new ArrayList<>();
  /** Called with site and n whenever a change of somebody else arrives. */
  public volatile BiConsumer<Integer, Long> onChange = (site, n) -> {};

  private UUID document;
  private final Deque<Pending> pending = new ArrayDeque<>();
  private long lastN;
  private WebSocket socket;
  private volatile boolean welcomed;

  public Browser(String base) {
    this(base, new CookieManager(null, CookiePolicy.ACCEPT_ALL));
  }

  private Browser(String base, CookieManager cookies) {
    this.base = base;
    this.cookies = cookies;
    this.http = HttpClient.newBuilder().cookieHandler(cookies).build();
  }

  /** Another tab of the same person, possibly reaching another server. */
  public Browser tab(String base) {
    return new Browser(base, cookies);
  }

  // ---------- requests ----------

  public HttpResponse<String> call(String method, String path, Object body) {
    try {
      if (!method.equals("GET") && token() == null) {
        call("GET", "/api/session", null);
      }
      HttpRequest.Builder request =
          HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(20));
      if (token() != null) {
        request.header("X-XSRF-TOKEN", token());
      }
      if (body != null) {
        request.header("Content-Type", "application/json");
      }
      request.method(
          method,
          body == null
              ? HttpRequest.BodyPublishers.noBody()
              : HttpRequest.BodyPublishers.ofString(TextJson.MAPPER.writeValueAsString(body)));
      return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  public JsonNode json(String method, String path, Object body) {
    HttpResponse<String> response = call(method, path, body);
    if (response.statusCode() >= 300) {
      throw new IllegalStateException(
          method + " " + path + " answered " + response.statusCode() + " " + response.body());
    }
    return response.body().isEmpty() ? null : TextJson.MAPPER.readTree(response.body());
  }

  private String token() {
    return cookies.getCookieStore().getCookies().stream()
        .filter(cookie -> cookie.getName().equals("XSRF-TOKEN") && !cookie.getValue().isEmpty())
        .map(HttpCookie::getValue)
        .findFirst()
        .orElse(null);
  }

  public Browser register(String name) {
    json(
        "POST",
        "/api/accounts",
        Map.of("email", name.toLowerCase() + "@example.com", "name", name, "password", "long-enough"));
    return this;
  }

  public Browser signIn(String email, String password) {
    json("POST", "/api/session", Map.of("email", email, "password", password));
    return this;
  }

  public UUID create(String title) {
    return UUID.fromString(
        json("POST", "/api/documents", Map.of("title", title)).get("id").stringValue());
  }

  public void invite(UUID document, String name, String role) {
    json(
        "POST",
        "/api/documents/" + document + "/people",
        Map.of("email", name.toLowerCase() + "@example.com", "role", role));
  }

  // ---------- live editing ----------

  public Browser open(UUID document) {
    this.document = document;
    connect();
    waitFor(() -> welcomed || refused != null, "a welcome");
    return this;
  }

  /** Continues after a lost connection: same tab, same numbers, unconfirmed changes first. */
  public void connect() {
    connect(base, "");
  }

  /** The same from a page at another address, which brings a ticket. */
  public Browser openFrom(String origin, String ticket, UUID document) {
    this.document = document;
    connect(origin, "?ticket=" + ticket);
    waitFor(() -> welcomed || refused != null, "a welcome");
    return this;
  }

  private void connect(String origin, String query) {
    welcomed = false;
    ObjectNode open =
        TextJson.MAPPER.createObjectNode().put("t", "open").put("document", document.toString());
    WebSocket opened =
        http.newWebSocketBuilder()
            .header("Origin", origin)
            .connectTimeout(Duration.ofSeconds(5))
            .buildAsync(URI.create(base.replace("http", "ws") + "/live" + query), new Listener())
            .join();
    synchronized (this) {
      if (socket != null) {
        socket.abort();
      }
      socket = opened;
      note("opened");
      if (site >= 0) {
        open.put("site", site).put("since", seq);
      }
      send(open);
    }
  }

  private synchronized void send(ObjectNode message) {
    try {
      socket.sendText(TextJson.write(message), true).join();
    } catch (RuntimeException e) {
      // The connection is gone, and this may be the only sign of it: Java doesn't always report a
      // broken connection. Whatever was not confirmed is sent again after reconnecting.
      note("could not send: " + e.getMessage());
      welcomed = false;
    }
  }

  public void raw(String message) {
    send((ObjectNode) TextJson.MAPPER.readTree(message));
  }

  /** Applies the edit here at once and sends it. Returns its number. */
  public synchronized long edit(java.util.function.Function<SharedText, List<Op>> edit) {
    List<Op> ops = edit.apply(text);
    ops.forEach(
        op -> {
          text.check(op, site);
          text.apply(op);
        });
    Pending change = new Pending(++lastN, ops);
    pending.add(change);
    if (welcomed) {
      submit(site, change);
    }
    return change.n();
  }

  /** Types at the very beginning, or after a character. */
  public long type(String content, Id after) {
    return edit(
        t -> List.of(new Op.Insert(new Id(t.clock() + 1, site), after, content, Map.of())));
  }

  /** Sends the same change once more, as happens when an answer got lost. */
  public synchronized void submitAgain(int site, long n, List<Op> ops) {
    submit(site, new Pending(n, ops));
  }

  private void submit(int site, Pending change) {
    ObjectNode message = TextJson.MAPPER.createObjectNode().put("t", "change");
    message.put("site", site).put("n", change.n()).set("ops", TextJson.writeOps(change.ops()));
    send(message);
  }

  public synchronized void cursor(Id from, Id to) {
    ObjectNode message = TextJson.MAPPER.createObjectNode().put("t", "cursor");
    message.putArray("from").add(from.counter()).add(from.site());
    message.putArray("to").add(to.counter()).add(to.site());
    send(message);
  }

  public synchronized boolean settled() {
    return pending.isEmpty() && welcomed;
  }

  public boolean connected() {
    return welcomed;
  }

  public synchronized String fingerprint() {
    return text.fingerprint();
  }

  private synchronized void receive(WebSocket source, JsonNode message) {
    if (source != socket) {
      // A late message from a connection that has been replaced. The new one brings it again.
      return;
    }
    switch (message.get("t").stringValue()) {
      case "welcome" -> {
        site = message.get("site").intValue();
        role = message.get("role").stringValue();
        server = message.get("server").stringValue();
        title = message.get("title").stringValue();
        people.clear();
        message.get("people").forEach(p -> people.put(p.get("site").intValue(), p));
        if (message.has("state")) {
          text = TextJson.readState(message.get("state"));
          seq = message.get("seq").longValue();
        }
        long received = message.get("received").longValue();
        pending.removeIf(change -> change.n() <= received);
        lastN = Math.max(lastN, received);
        welcomed = true;
        note("welcome by " + server + ", received " + received);
        pending.forEach(change -> submit(site, change));
      }
      case "changes" ->
          message
              .get("list")
              .forEach(
                  change -> {
                    int author = change.get("site").intValue();
                    long n = change.get("n").longValue();
                    if (change.get("seq").longValue() != seq + 1) {
                      throw new IllegalStateException("Changes arrived out of order");
                    }
                    TextJson.readOps(change.get("ops")).forEach(text::apply);
                    seq++;
                    if (author == site) {
                      pending.removeIf(p -> p.n() <= n);
                    }
                    onChange.accept(author, n);
                  });
      case "received" -> pending.removeIf(p -> p.n() <= message.get("n").longValue());
      case "here" -> people.put(message.at("/person/site").intValue(), message.get("person"));
      case "left" -> people.remove(message.at("/person/site").intValue());
      case "role" -> role = message.get("role").stringValue();
      case "title" -> title = message.get("title").stringValue();
      case "check" -> check = message;
      case "refused" -> refused = message.get("reason").stringValue();
      default -> notices.add(message.get("t").stringValue());
    }
  }

  private synchronized String describe() {
    return "Tab %d on %s: welcomed %s, %d changes seen, %d of %d waiting, connection %s, history %s"
        .formatted(
            site, server, welcomed, seq, pending.size(), lastN,
            socket == null ? "none" : socket.isOutputClosed() + "/" + socket.isInputClosed(),
            String.join(", ", events));
  }

  /** The last things that happened to the connection, for finding out what went wrong. */
  private final Deque<String> events = new ArrayDeque<>();

  private synchronized void note(String event) {
    events.add(System.nanoTime() / 1_000_000 % 1_000_000 + " " + event);
    if (events.size() > 14) {
      events.removeFirst();
    }
  }

  public void waitFor(BooleanSupplier condition, String what) {
    long end = System.nanoTime() + 20_000_000_000L;
    while (true) {
      synchronized (this) {
        if (condition.getAsBoolean()) {
          return;
        }
      }
      if (System.nanoTime() > end) {
        throw new AssertionError("Waited too long for " + what + ". " + describe());
      }
      try {
        Thread.sleep(5);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  /** Loses the connection without a word. */
  public void drop() {
    welcomed = false;
    socket.abort();
  }

  @Override
  public void close() {
    if (socket != null) {
      drop();
    }
    http.shutdownNow();
  }

  private class Listener implements WebSocket.Listener {
    private final StringBuilder parts = new StringBuilder();

    @Override
    public CompletionStage<?> onText(WebSocket source, CharSequence data, boolean last) {
      parts.append(data);
      if (last) {
        String message = parts.toString();
        parts.setLength(0);
        try {
          receive(source, TextJson.MAPPER.readTree(message));
        } catch (RuntimeException e) {
          notices.add("error: " + e);
          e.printStackTrace();
        }
      }
      source.request(1);
      return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket source, int code, String reason) {
      note((source == socket ? "closed " : "old closed ") + code);
      if (source == socket) {
        welcomed = false;
      }
      return null;
    }

    @Override
    public void onError(WebSocket source, Throwable error) {
      note((source == socket ? "failed " : "old failed ") + error);
      if (source == socket) {
        welcomed = false;
      }
    }
  }
}
