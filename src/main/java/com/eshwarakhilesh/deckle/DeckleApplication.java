package com.eshwarakhilesh.deckle;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DeckleApplication {
  public static void main(String[] args) {
    useDatabaseUrl(System.getenv("DATABASE_URL"), System.getenv("DB_SCHEMA"));
    SpringApplication.run(DeckleApplication.class, args);
  }

  /**
   * Many hosts describe the database in one address, postgresql://user:password@host:port/name. Java
   * wants the three parts on their own. With a schema, several apps can share a small database.
   */
  static void useDatabaseUrl(String address, String schema) {
    if (address == null || address.isBlank()) {
      return;
    }
    URI uri = URI.create(address);
    String[] user = uri.getRawUserInfo().split(":", 2);
    String options = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
    if (schema != null && !schema.isBlank()) {
      // Set on every connection. Neon ignores a schema in the address.
      System.setProperty("spring.datasource.hikari.schema", schema);
      System.setProperty("spring.flyway.schemas", schema);
    }
    System.setProperty(
        "spring.datasource.url",
        "jdbc:postgresql://%s%s%s%s"
            .formatted(
                // Neon also offers an address that shares connections. Signals between servers need a
                // connection of their own, so we take the direct one.
                uri.getHost().replace("-pooler.", "."),
                uri.getPort() < 0 ? "" : ":" + uri.getPort(),
                uri.getPath(),
                options));
    System.setProperty("spring.datasource.username", decode(user[0]));
    System.setProperty("spring.datasource.password", decode(user[1]));
  }

  private static String decode(String text) {
    // A plus is a plus here. Only in forms does it mean a space.
    return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
  }
}
