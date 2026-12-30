package com.eshwarakhilesh.deckle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eshwarakhilesh.deckle.lab.Browser;
import com.eshwarakhilesh.deckle.lab.Cluster;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class HttpTest {
  private static Cluster cluster;
  private static Browser asha, ravi;

  @BeforeAll
  static void start() throws Exception {
    cluster = new Cluster(2, 0);
    asha = new Browser(cluster.url()).register("Asha");
    ravi = new Browser(cluster.url()).register("Ravi");
  }

  @AfterAll
  static void stop() throws Exception {
    cluster.close();
  }

  @Test
  void aSessionWorksOnEveryServer() {
    for (int i = 0; i < 2; i++) {
      assertThat(asha.tab(cluster.url(i)).json("GET", "/api/session", null).get("name").stringValue()).isEqualTo("Asha");
    }
  }

  @Test
  void signingInAndOut() {
    Browser visitor = new Browser(cluster.url());
    assertThat(visitor.call("GET", "/api/documents", null).statusCode()).isEqualTo(401);
    visitor.register("Meera");
    assertThat(visitor.json("GET", "/api/documents", null)).isEmpty();
    assertThat(visitor.call("DELETE", "/api/session", null).statusCode()).isEqualTo(204);
    assertThat(visitor.call("GET", "/api/session", null).statusCode()).isEqualTo(401);
    visitor.signIn("MEERA@example.com", "long-enough");
    var taken = new Browser(cluster.url()).call("POST", "/api/accounts", Map.of("email", "Meera@Example.com", "name", "M", "password", "long-enough"));
    assertThat(taken.statusCode()).isEqualTo(409);
    var incomplete = visitor.call("POST", "/api/accounts", Map.of("email", "x", "name", "", "password", "short"));
    assertThat(incomplete.statusCode()).isEqualTo(422);
    assertThat(incomplete.body()).contains("Enter a full email address", "Enter your name", "Use at least 8 characters");
  }

  @Test
  void guessingPasswordsIsStopped() {
    new Browser(cluster.url()).register("Target");
    Browser thief = new Browser(cluster.url());
    for (int i = 0; i < 8; i++) {
      assertThat(guess(thief, "wrong-" + i)).isEqualTo(401);
    }
    assertThat(guess(thief, "long-enough")).isEqualTo(429);
  }

  private static int guess(Browser browser, String password) {
    return browser.call("POST", "/api/session", Map.of("email", "target@example.com", "password", password)).statusCode();
  }

  @Test
  void requestsFromOtherSitesAreRefused() throws Exception {
    HttpRequest forged = HttpRequest.newBuilder(URI.create(cluster.url() + "/api/session")).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build();
    assertThat(HttpClient.newHttpClient().send(forged, HttpResponse.BodyHandlers.discarding()).statusCode()).isIn(401, 403);
    HttpClient client = HttpClient.newHttpClient();
    for (String origin : List.of("http://evil.example", cluster.url())) {
      // The first comes from another site, the second is not signed in.
      assertThatThrownBy(() -> client.newWebSocketBuilder().header("Origin", origin).buildAsync(URI.create(cluster.url().replace("http", "ws") + "/live"), new java.net.http.WebSocket.Listener() {}).join())
          .hasMessageContaining("WebSocketHandshakeException");
    }
  }

  @Test
  void aSignedInBrowserOnAForeignPageCantConnect() {
    assertThatThrownBy(() -> asha.tab(cluster.url().replace("localhost", "127.0.0.1")).open(asha.create("Foreign")));
  }

  @Test
  void documentsOfOthersLookLikeTheyDontExist() {
    UUID secret = asha.create("Secret");
    for (String path : List.of("/sharing", "/comments", "/sessions", "/changes", "/writers")) {
      assertThat(ravi.call("GET", "/api/documents/" + secret + path, null).statusCode()).as(path).isEqualTo(404);
    }
    assertThat(ravi.call("PUT", "/api/documents/" + secret + "/title", Map.of("title", "Mine")).statusCode()).isEqualTo(404);
    assertThat(ravi.json("GET", "/api/documents", null).toString()).doesNotContain("Secret");
  }

  @Test
  void onlyTheOwnerSharesAndDeletes() {
    UUID document = asha.create("Plans");
    asha.invite(document, "Ravi", "EDITOR");
    String path = "/api/documents/" + document;
    assertThat(ravi.call("POST", path + "/people", Map.of("email", "asha@example.com", "role", "VIEWER")).statusCode()).isEqualTo(403);
    assertThat(ravi.call("PUT", path + "/link", Map.of("role", "EDITOR")).statusCode()).isEqualTo(403);
    assertThat(ravi.call("DELETE", path, null).statusCode()).isEqualTo(403);
    assertThat(asha.call("POST", path + "/people", Map.of("email", "ravi@example.com", "role", "OWNER")).statusCode()).isEqualTo(422);
    asha.json("DELETE", path, null);
    assertThat(ravi.call("GET", path + "/changes", null).statusCode()).isEqualTo(404);
    asha.json("POST", path + "/restoration", null);
    assertThat(ravi.call("GET", path + "/changes", null).statusCode()).isEqualTo(200);
  }

  @Test
  void aLinkOpensADocumentUntilItIsSwitchedOff() {
    UUID document = asha.create("By link");
    String path = "/api/documents/" + document;
    asha.json("PUT", path + "/link", Map.of("role", "VIEWER"));
    String key = asha.json("GET", path + "/sharing", null).at("/link/key").stringValue();
    assertThat(ravi.call("POST", path + "/visits", Map.of("key", "guess")).statusCode()).isEqualTo(404);
    ravi.json("POST", path + "/visits", Map.of("key", key));
    JsonNode seen = ravi.json("GET", path + "/sharing", null);
    assertThat(seen.get("people")).hasSize(2);
    assertThat(seen.get("link").isNull()).isTrue();
    asha.json("PUT", path + "/link", java.util.Collections.singletonMap("role", null));
    asha.json("PUT", path + "/link", Map.of("role", "EDITOR"));
    assertThat(asha.json("GET", path + "/sharing", null).at("/link/key").stringValue()).isNotEqualTo(key);
  }

  @Test
  void searchFindsTitlesAndText() {
    UUID document = asha.create("Monsoon 100% notes");
    try (Browser tab = asha.tab(cluster.url(0)).open(document)) {
      tab.type("The umbrella factory opens in June", null);
      tab.waitFor(() -> found("umbrella factory"), "the text to be searchable");
    }
    assertThat(found("onsoo")).isTrue();
    assertThat(found("100%")).isTrue();
    assertThat(found("snow")).isFalse();
  }

  private static boolean found(String words) {
    String query = java.net.URLEncoder.encode(words, java.nio.charset.StandardCharsets.UTF_8);
    return asha.json("GET", "/api/documents?search=" + query, null).toString().contains("Monsoon");
  }

  @Test
  void commentsAreDiscussedAndResolved() {
    UUID document = asha.create("Draft");
    asha.invite(document, "Ravi", "EDITOR");
    String path = "/api/documents/" + document + "/comments";
    try (Browser tab = ravi.tab(cluster.url(1)).open(document)) {
      asha.json("POST", path, Map.of("body", "Is this right?", "quote", "text", "from", Map.of("counter", 2, "site", 1), "to", Map.of("counter", 5, "site", 1)));
      tab.waitFor(() -> tab.notices.contains("comments"), "the news about the comment");
    }
    String id = ravi.json("GET", path, null).at("/0/id").stringValue();
    ravi.json("POST", path + "/" + id + "/replies", Map.of("body", "Yes"));
    ravi.json("PUT", path + "/" + id + "/resolution", Map.of("resolved", true));
    JsonNode comments = asha.json("GET", path, null);
    assertThat(comments).hasSize(2);
    assertThat(comments.at("/0/resolved").booleanValue()).isTrue();
    assertThat(comments.at("/1/author").stringValue()).isEqualTo("Ravi");
    assertThat(comments.at("/1/parentId").stringValue()).isEqualTo(id);
  }
}
