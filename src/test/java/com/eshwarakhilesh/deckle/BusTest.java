package com.eshwarakhilesh.deckle;

import static org.assertj.core.api.Assertions.assertThat;

import com.eshwarakhilesh.deckle.lab.Browser;
import com.eshwarakhilesh.deckle.lab.Cluster;
import java.net.ServerSocket;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import redis.embedded.RedisServer;

class BusTest {

  @Test
  void changesArriveEvenIfAllSignalsAreLost() throws Exception {
    try (Cluster cluster = new Cluster(2, 0, "--deckle.bus=silent")) {
      converse(cluster, false);
    }
  }

  @Test
  void redisConnectsTheServers() throws Exception {
    int port;
    try (ServerSocket free = new ServerSocket(0)) {
      port = free.getLocalPort();
    }
    RedisServer redis = new RedisServer(port);
    redis.start();
    try (Cluster cluster = new Cluster(2, 0, "--deckle.bus=redis", "--spring.data.redis.url=redis://localhost:" + port)) {
      converse(cluster, true);
    } finally {
      redis.stop();
    }
  }

  private static void converse(Cluster cluster, boolean presence) {
    Browser asha = new Browser(cluster.url()).register("Asha");
    UUID document = asha.create("Signals");
    try (Browser first = asha.tab(cluster.url(0)).open(document);
        Browser second = asha.tab(cluster.url(1)).open(document)) {
      first.type("one", null);
      second.waitFor(() -> second.text.toString().equals("one\n"), "the first word");
      second.type("two ", null);
      first.waitFor(() -> first.text.toString().equals("two one\n"), "the second word");
      assertThat(first.fingerprint()).isEqualTo(second.fingerprint());
      if (presence) {
        first.waitFor(() -> first.people.containsKey(second.site), "the other tab");
      }
    }
  }
}
