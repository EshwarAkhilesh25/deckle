package com.eshwarakhilesh.deckle.documents;

import com.eshwarakhilesh.deckle.accounts.AccountService;
import com.eshwarakhilesh.deckle.accounts.SignedIn;
import com.eshwarakhilesh.deckle.live.Bus;
import com.eshwarakhilesh.deckle.live.Bus.Signal;
import com.eshwarakhilesh.deckle.shared.Problem;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DocumentService {
  public record Summary(
      UUID id,
      String title,
      String preview,
      Role role,
      String ownerName,
      OffsetDateTime updatedAt,
      String[] people) {}

  public record Member(UUID accountId, String name, String email, Role role) {}

  public record Link(String key, Role role) {}

  public record Sharing(List<Member> people, Link link) {}

  private final JdbcClient jdbc;
  private final AccountService accounts;
  private final TransactionTemplate transaction;
  private final Bus bus;
  private final SecureRandom random = new SecureRandom();

  DocumentService(
      JdbcClient jdbc, AccountService accounts, TransactionTemplate transaction, Bus bus) {
    this.jdbc = jdbc;
    this.accounts = accounts;
    this.transaction = transaction;
    this.bus = bus;
  }

  // ---------- access ----------

  public Optional<Role> role(UUID document, UUID account) {
    return jdbc.sql(
            """
            select m.role from members m join documents d on d.id = m.document_id
            where m.document_id = :document and m.account_id = :account and d.deleted_at is null""")
        .param("document", document)
        .param("account", account)
        .query(Role.class)
        .optional();
  }

  /** A document you can't open looks exactly like one that doesn't exist. */
  public Role require(UUID document, SignedIn user) {
    return role(document, user.id())
        .orElseThrow(() -> Problem.notFound("This document doesn't exist or isn't shared with you"));
  }

  private void requireOwner(UUID document, SignedIn user) {
    if (require(document, user) != Role.OWNER) {
      throw Problem.forbidden("Only the owner can do this");
    }
  }

  // ---------- library ----------

  public List<Summary> list(SignedIn user, String search) {
    String words = search == null ? "" : search.strip();
    return jdbc.sql(
            """
            select d.id, d.title, left(d.body, 600) preview, m.role, o.name owner_name,
              d.updated_at,
              array(select a.name from members p join accounts a on a.id = p.account_id
                where p.document_id = d.id order by p.role = 'OWNER' desc, a.name limit 6) people
            from members m
            join documents d on d.id = m.document_id
            join accounts o on o.id = d.owner_id
            where m.account_id = :account and d.deleted_at is null
              and (:words = '' or d.title ilike :pattern escape '\\'
                or d.search @@ websearch_to_tsquery('simple', :words))
            order by d.updated_at desc limit 100""")
        .param("account", user.id())
        .param("words", words)
        .param("pattern", "%" + words.replaceAll("([\\\\%_])", "\\\\$1") + "%")
        .query(
            (row, i) ->
                new Summary(
                    row.getObject("id", UUID.class),
                    row.getString("title"),
                    row.getString("preview"),
                    Role.valueOf(row.getString("role")),
                    row.getString("owner_name"),
                    row.getObject("updated_at", OffsetDateTime.class),
                    (String[]) row.getArray("people").getArray()))
        .list();
  }

  public UUID create(SignedIn user, String title) {
    return transaction.execute(
        status -> {
          UUID id =
              jdbc.sql(
                      "insert into documents (title, owner_id) values (:title, :owner) returning id")
                  .param("title", title.strip())
                  .param("owner", user.id())
                  .query(UUID.class)
                  .single();
          addMember(id, user.id(), Role.OWNER);
          return id;
        });
  }

  public void rename(UUID document, SignedIn user, String title) {
    if (!require(document, user).canEdit()) {
      throw Problem.forbidden("You can read this document but not change it");
    }
    jdbc.sql("update documents set title = :title where id = :id")
        .param("title", title.strip())
        .param("id", document)
        .update();
    bus.publish(Signal.title(document, title.strip()));
  }

  public void delete(UUID document, SignedIn user) {
    requireOwner(document, user);
    jdbc.sql("update documents set deleted_at = now() where id = :id")
        .param("id", document)
        .update();
    bus.publish(Signal.access(document));
  }

  public void restore(UUID document, SignedIn user) {
    int found =
        jdbc.sql(
                """
                update documents set deleted_at = null
                where id = :id and owner_id = :owner and deleted_at is not null""")
            .param("id", document)
            .param("owner", user.id())
            .update();
    if (found == 0) {
      throw Problem.notFound("There is no such deleted document");
    }
  }

  // ---------- sharing ----------

  public Sharing sharing(UUID document, SignedIn user) {
    Role role = require(document, user);
    List<Member> people =
        jdbc.sql(
                """
                select a.id account_id, a.name, a.email, m.role
                from members m join accounts a on a.id = m.account_id
                where m.document_id = :document order by m.role = 'OWNER' desc, a.name""")
            .param("document", document)
            .query(Member.class)
            .list();
    Link link =
        role != Role.OWNER
            ? null
            : jdbc.sql(
                    """
                    select link_key as key, link_role as role from documents
                    where id = :document and link_role is not null""")
                .param("document", document)
                .query(Link.class)
                .optional()
                .orElse(null);
    return new Sharing(people, link);
  }

  public void invite(UUID document, SignedIn user, String email, Role role) {
    requireOwner(document, user);
    SignedIn guest =
        accounts
            .find(email)
            .orElseThrow(
                () -> Problem.notFound("Nobody has registered with this email. Send a link instead."));
    if (guest.id().equals(user.id())) {
      throw Problem.conflict("You are already the owner");
    }
    addMember(document, guest.id(), role);
    bus.publish(Signal.access(document));
  }

  public void remove(UUID document, SignedIn user, UUID account) {
    // Everybody may leave by themselves; only the owner may remove others.
    if (!account.equals(user.id())) {
      requireOwner(document, user);
    } else if (require(document, user) == Role.OWNER) {
      throw Problem.conflict("The owner can't leave. Delete the document instead.");
    }
    jdbc.sql("delete from members where document_id = :document and account_id = :account")
        .param("document", document)
        .param("account", account)
        .update();
    bus.publish(Signal.access(document));
  }

  /** Opens the document to anyone with the link, or closes it again if the role is null. */
  public void changeLink(UUID document, SignedIn user, Role role) {
    requireOwner(document, user);
    byte[] key = new byte[24];
    random.nextBytes(key);
    // Closing the link forgets its key, so an old copy never works again.
    jdbc.sql(
            """
            update documents set link_role = :role,
              link_key = case when :role::text is null then null else coalesce(link_key, :key) end
            where id = :id""")
        .param("role", role == null ? null : role.name(), java.sql.Types.VARCHAR)
        .param("key", Base64.getUrlEncoder().withoutPadding().encodeToString(key))
        .param("id", document)
        .update();
  }

  /** Follows a link. Somebody who already has access never loses any by it. */
  public void join(UUID document, SignedIn user, String key) {
    Optional<Role> role =
        jdbc.sql(
                """
                select link_role from documents
                where id = :id and link_key = :key and deleted_at is null""")
            .param("id", document)
            .param("key", key)
            .query(Role.class)
            .optional();
    if (role.isEmpty()) {
      require(document, user);
      return;
    }
    jdbc.sql(
            """
            insert into members (document_id, account_id, role) values (:document, :account, :role)
            on conflict (document_id, account_id) do update set role = excluded.role
            where members.role = 'VIEWER'""")
        .param("document", document)
        .param("account", user.id())
        .param("role", role.get().name())
        .update();
  }

  private void addMember(UUID document, UUID account, Role role) {
    jdbc.sql(
            """
            insert into members (document_id, account_id, role) values (:document, :account, :role)
            on conflict (document_id, account_id) do update set role = excluded.role""")
        .param("document", document)
        .param("account", account)
        .param("role", role.name())
        .update();
  }
}
