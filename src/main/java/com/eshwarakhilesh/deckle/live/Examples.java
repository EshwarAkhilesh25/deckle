package com.eshwarakhilesh.deckle.live;

import com.eshwarakhilesh.deckle.accounts.AccountService;
import com.eshwarakhilesh.deckle.accounts.Guest;
import com.eshwarakhilesh.deckle.accounts.SignedIn;
import com.eshwarakhilesh.deckle.documents.DocumentService;
import com.eshwarakhilesh.deckle.documents.Role;
import com.eshwarakhilesh.deckle.live.ChangeLog.Change;
import com.eshwarakhilesh.deckle.shared.Problem;
import com.eshwarakhilesh.deckle.text.TextJson;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Fills a public demo. Everybody can change what belongs to its accounts, so at every start the
 * examples are written anew, change by change as two people once wrote them.
 */
@Component
@ConditionalOnProperty("deckle.demo-accounts")
class Examples {
  private final JdbcClient jdbc;
  private final AccountService accounts;
  private final DocumentService documents;
  private final ChangeLog changeLog;
  private final TransactionTemplate transaction;

  Examples(
      JdbcClient jdbc,
      AccountService accounts,
      DocumentService documents,
      ChangeLog changeLog,
      TransactionTemplate transaction) {
    this.jdbc = jdbc;
    this.accounts = accounts;
    this.documents = documents;
    this.changeLog = changeLog;
    this.transaction = transaction;
  }

  @EventListener(ApplicationReadyEvent.class)
  void write() throws IOException {
    JsonNode examples;
    try (var file = new ClassPathResource("examples.json").getInputStream()) {
      examples = TextJson.MAPPER.readTree(file);
    }
    Map<String, SignedIn> people = new HashMap<>();
    Guest.ALL.forEach(guest -> people.put(guest.email(), welcome(guest)));
    transaction.executeWithoutResult(
        status -> {
          // Two servers that start together take turns.
          jdbc.sql("select 1 from pg_advisory_xact_lock(4711)").query(Integer.class).single();
          clear(people.values().stream().map(SignedIn::id).toList());
          examples.get("documents").forEach(example -> write(example, people));
        });
  }

  private SignedIn welcome(Guest guest) {
    return accounts
        .find(guest.email())
        .orElseGet(
            () -> {
              try {
                return accounts.register(guest.email(), guest.name(), guest.password());
              } catch (Problem e) {
                // Another server was faster.
                return accounts.find(guest.email()).orElseThrow();
              }
            });
  }

  private void clear(List<UUID> guests) {
    String theirs = " where document_id in (select id from documents where owner_id in (:guests))";
    jdbc.sql("delete from comments" + theirs + " and parent_id is not null").param("guests", guests).update();
    for (String table : List.of("comments", "snapshots", "changes", "sites", "members")) {
      jdbc.sql("delete from " + table + theirs).param("guests", guests).update();
    }
    jdbc.sql("delete from documents where owner_id in (:guests)").param("guests", guests).update();
  }

  private void write(JsonNode example, Map<String, SignedIn> people) {
    SignedIn owner = people.get(example.get("owner").stringValue());
    UUID document = documents.create(owner, example.get("title").stringValue());
    for (JsonNode member : example.get("members")) {
      documents.invite(document, owner, member.get("email").stringValue(), Role.valueOf(member.get("role").stringValue()));
    }
    for (JsonNode site : example.get("sites")) {
      changeLog.addSite(document, people.get(site.get("email").stringValue()).id());
    }
    List<Change> changes = new ArrayList<>();
    Map<Integer, Long> received = new HashMap<>();
    for (JsonNode change : example.get("changes")) {
      int site = change.get("site").intValue();
      long n = change.get("n").longValue();
      changes.add(new Change(changes.size() + 1, site, n, change.get("ops").toString()));
      received.merge(site, n, Math::max);
    }
    if (!changes.isEmpty()) {
      changeLog.append(document, changes);
      changeLog.received(document, received);
      changeLog.saveBody(document, changes.size(), changeLog.load(document, changes.size()).text().toString());
    }
    UUID first = null;
    for (JsonNode comment : example.get("comments")) {
      UUID id = comment(document, people.get(comment.get("email").stringValue()).id(), first, comment);
      first = first == null ? id : first;
    }
  }

  private UUID comment(UUID document, UUID account, UUID parent, JsonNode comment) {
    boolean answer = parent != null;
    return jdbc.sql(
            """
            insert into comments (document_id, parent_id, account_id, body,
              from_counter, from_site, to_counter, to_site, quote, created_at)
            values (:document, :parent, :account, :body,
              :fromCounter, :fromSite, :toCounter, :toSite, :quote, clock_timestamp())
            returning id""")
        .param("document", document)
        .param("parent", parent, java.sql.Types.OTHER)
        .param("account", account)
        .param("body", comment.get("body").stringValue())
        .param("fromCounter", answer ? null : comment.get("fromCounter").longValue(), java.sql.Types.BIGINT)
        .param("fromSite", answer ? null : comment.get("fromSite").intValue(), java.sql.Types.INTEGER)
        .param("toCounter", answer ? null : comment.get("toCounter").longValue(), java.sql.Types.BIGINT)
        .param("toSite", answer ? null : comment.get("toSite").intValue(), java.sql.Types.INTEGER)
        .param("quote", answer ? null : comment.get("quote").stringValue(), java.sql.Types.VARCHAR)
        .query(UUID.class)
        .single();
  }
}
