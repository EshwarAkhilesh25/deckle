package com.eshwarakhilesh.deckle.lab;

import com.eshwarakhilesh.deckle.DeckleApplication;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** Several real servers, one database and a load balancer, all on this machine. */
public class Cluster implements AutoCloseable {
  private static final class Server {
    String name;
    int port;
    ConfigurableApplicationContext context;
  }

  volatile Robots robots;
  private final EmbeddedPostgres database;
  private final LoadBalancer balancer;
  private final String[] settings;
  private final List<Server> servers = new ArrayList<>();

  public Cluster(int size, int port, String... settings) throws IOException {
    this.settings = settings;
    database = EmbeddedPostgres.builder().setServerConfig("max_connections", "200").start();
    balancer = new LoadBalancer(port);
    for (int i = 0; i < size; i++) {
      Server server = new Server();
      server.name = "server-" + (i + 1);
      try (ServerSocket free = new ServerSocket(0)) {
        server.port = free.getLocalPort();
      }
      servers.add(server);
      start(i);
    }
  }

  public synchronized void start(int index) {
    Server server = servers.get(index);
    if (server.context != null) {
      return;
    }
    List<String> arguments =
        new ArrayList<>(
            List.of(
                "--server.port=" + server.port,
                "--server.address=127.0.0.1",
                "--deckle.server-name=" + server.name,
                "--spring.datasource.url=" + database.getJdbcUrl("postgres", "postgres"),
                "--spring.datasource.username=postgres",
                "--spring.datasource.password=postgres",
                "--spring.main.banner-mode=off",
                "--logging.level.root=warn"));
    arguments.addAll(Arrays.asList(settings));
    server.context =
        new SpringApplicationBuilder(DeckleApplication.class)
            .initializers(
                context -> context.getBeanFactory().registerSingleton("cluster", this))
            .run(arguments.toArray(String[]::new));
    balancer.add(server.port);
  }

  /** All connections break at once and nothing gets a chance to say goodbye. */
  public synchronized void crash(int index) {
    Server server = servers.get(index);
    if (server.context == null) {
      return;
    }
    balancer.cut(server.port);
    ConfigurableApplicationContext context = server.context;
    server.context = null;
    context.close();
  }

  public record Status(String name, boolean running) {}

  public List<Status> status() {
    return servers.stream().map(s -> new Status(s.name, s.context != null)).toList();
  }

  public long running() {
    return servers.stream().filter(server -> server.context != null).count();
  }

  public String url() {
    return "http://localhost:" + balancer.port();
  }

  /** The address of one server, without the load balancer in between. */
  public String url(int index) {
    return "http://localhost:" + servers.get(index).port;
  }

  public <T> T bean(Class<T> type) {
    return servers.stream()
        .filter(server -> server.context != null)
        .findFirst()
        .orElseThrow()
        .context
        .getBean(type);
  }

  @Override
  public void close() throws IOException {
    for (int i = 0; i < servers.size(); i++) {
      crash(i);
    }
    balancer.close();
    database.close();
  }
}
