package com.eshwarakhilesh.deckle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eshwarakhilesh.deckle.lab.Browser;
import com.eshwarakhilesh.deckle.lab.Cluster;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The way it runs on the internet: public accounts, and the page at another address. */
class HostedTest {
  private static final String PAGE = "https://deckle.example";
  private static Cluster cluster;

  @BeforeAll
  static void start() throws Exception {
    cluster = new Cluster(1, 0, "--deckle.demo-accounts=true", "--deckle.web-urls=" + PAGE + ",https://other.example");
  }

  @AfterAll
  static void stop() throws Exception {
    cluster.close();
  }

  private static Browser guest(String name) {
    return new Browser(cluster.url()).signIn(name + "@example.com", "demo-password");
  }

  private static JsonNode boat(Browser browser) {
    for (JsonNode document : browser.json("GET", "/api/documents", null)) {
      if (document.get("title").stringValue().equals("How we built the boat")) {
        return document;
      }
    }
    throw new AssertionError("The example is missing");
  }

  private static UUID id(JsonNode document) {
    return UUID.fromString(document.get("id").stringValue());
  }

  @Test
  void theExamplesAreRealDocuments() {
    assertThat(new Browser(cluster.url()).json("GET", "/api/guests", null)).hasSize(2);
    try (Browser asha = guest("asha"); Browser ravi = guest("ravi")) {
      assertThat(asha.json("GET", "/api/documents", null)).hasSize(3);
      JsonNode boat = boat(ravi);
      assertThat(boat.get("role").stringValue()).isEqualTo("EDITOR");
      assertThat(boat.get("preview").stringValue()).contains("four minutes");
      assertThat(asha.json("GET", "/api/documents?search=cedar", null)).hasSize(1);
      JsonNode comments = asha.json("GET", "/api/documents/" + id(boat) + "/comments", null);
      assertThat(comments).hasSize(2);
      asha.open(id(boat));
      assertThat(asha.text.toString()).startsWith("How we built the boat\nIt started with a drawing").contains("find a bucket");
      // New text goes on from there, and the other one sees it.
      ravi.open(id(boat));
      assertThat(asha.site).isGreaterThan(2);
      ravi.type("Hello from Ravi. ", null);
      asha.waitFor(() -> asha.text.toString().startsWith("Hello from Ravi. "), "Ravi's words");
    }
  }

  @Test
  void aTicketOpensTheLiveConnectionFromThePage() {
    try (Browser asha = guest("asha")) {
      UUID boat = id(boat(asha));
      String ticket = asha.json("GET", "/api/session/ticket", null).get("ticket").stringValue();
      try (Browser elsewhere = new Browser(cluster.url()).openFrom(PAGE, ticket, boat)) {
        assertThat(elsewhere.role).isEqualTo("OWNER");
        assertThat(elsewhere.text.toString()).contains("cedar");
      }
      String forged = (ticket.charAt(0) == 'a' ? 'b' : 'a') + ticket.substring(1);
      assertThatThrownBy(() -> new Browser(cluster.url()).openFrom(PAGE, forged, boat)).hasStackTraceContaining("401");
      assertThatThrownBy(() -> new Browser(cluster.url()).openFrom(PAGE, "", boat)).hasStackTraceContaining("401");
      assertThatThrownBy(() -> new Browser(cluster.url()).openFrom("https://evil.example", ticket, boat)).hasStackTraceContaining("403");
    }
    assertThat(new Browser(cluster.url()).call("GET", "/api/session/ticket", null).statusCode()).isEqualTo(401);
  }

  @Test
  void aSharedDatabaseIsDividedBySchemas() {
    try {
      DeckleApplication.useDatabaseUrl("postgresql://me:p%40ss+w@db-pooler.example:5433/apps?channel_binding=require", "deckle");
      assertThat(System.getProperty("spring.datasource.url")).isEqualTo("jdbc:postgresql://db.example:5433/apps?channel_binding=require&currentSchema=deckle");
      assertThat(System.getProperty("spring.datasource.password")).isEqualTo("p@ss+w");
      assertThat(System.getProperty("spring.flyway.schemas")).isEqualTo("deckle");
    } finally {
      for (String part : new String[] {"datasource.url", "datasource.username", "datasource.password", "flyway.schemas"}) {
        System.clearProperty("spring." + part);
      }
    }
  }
}
