package com.eshwarakhilesh.deckle.documents;

import com.eshwarakhilesh.deckle.accounts.SignedIn;
import com.eshwarakhilesh.deckle.live.Bus;
import com.eshwarakhilesh.deckle.live.Bus.Signal;
import com.eshwarakhilesh.deckle.shared.Problem;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/documents/{document}/comments")
class CommentController {
  record Comment(
      UUID id,
      UUID parentId,
      String author,
      String body,
      Long fromCounter,
      Integer fromSite,
      Long toCounter,
      Integer toSite,
      String quote,
      boolean resolved,
      OffsetDateTime createdAt) {}

  record Anchor(@Positive long counter, @PositiveOrZero int site) {}

  record NewComment(
      @NotBlank(message = "Write something") @Size(max = 4000, message = "This is too long")
          String body,
      @NotNull @Valid Anchor from,
      @NotNull @Valid Anchor to,
      @NotNull @Size(max = 300) String quote) {}

  record Reply(
      @NotBlank(message = "Write something") @Size(max = 4000, message = "This is too long")
          String body) {}

  record Resolution(boolean resolved) {}

  private final JdbcClient jdbc;
  private final DocumentService documents;
  private final Bus bus;

  CommentController(JdbcClient jdbc, DocumentService documents, Bus bus) {
    this.jdbc = jdbc;
    this.documents = documents;
    this.bus = bus;
  }

  @GetMapping
  List<Comment> list(@AuthenticationPrincipal SignedIn user, @PathVariable UUID document) {
    documents.require(document, user);
    return jdbc.sql(
            """
            select c.id, c.parent_id, a.name author, c.body, c.from_counter, c.from_site,
              c.to_counter, c.to_site, c.quote, c.resolved_at is not null resolved, c.created_at
            from comments c join accounts a on a.id = c.account_id
            where c.document_id = :document order by c.created_at""")
        .param("document", document)
        .query(Comment.class)
        .list();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  void add(
      @AuthenticationPrincipal SignedIn user,
      @PathVariable UUID document,
      @Valid @RequestBody NewComment body) {
    requireEditor(document, user);
    jdbc.sql(
            """
            insert into comments (document_id, account_id, body, from_counter, from_site,
              to_counter, to_site, quote)
            values (:document, :account, :body, :fromCounter, :fromSite, :toCounter, :toSite,
              :quote)""")
        .param("document", document)
        .param("account", user.id())
        .param("body", body.body().strip())
        .param("fromCounter", body.from().counter())
        .param("fromSite", body.from().site())
        .param("toCounter", body.to().counter())
        .param("toSite", body.to().site())
        .param("quote", body.quote())
        .update();
    bus.publish(Signal.comments(document));
  }

  @PostMapping("/{comment}/replies")
  @ResponseStatus(HttpStatus.CREATED)
  void reply(
      @AuthenticationPrincipal SignedIn user,
      @PathVariable UUID document,
      @PathVariable UUID comment,
      @Valid @RequestBody Reply body) {
    requireEditor(document, user);
    found(
        jdbc.sql(
                """
                insert into comments (document_id, parent_id, account_id, body)
                select document_id, id, :account, :body from comments
                where id = :comment and document_id = :document and parent_id is null""")
            .param("account", user.id())
            .param("body", body.body().strip())
            .param("comment", comment)
            .param("document", document)
            .update());
    bus.publish(Signal.comments(document));
  }

  @PutMapping("/{comment}/resolution")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void resolve(
      @AuthenticationPrincipal SignedIn user,
      @PathVariable UUID document,
      @PathVariable UUID comment,
      @RequestBody Resolution body) {
    requireEditor(document, user);
    found(
        jdbc.sql(
                """
                update comments set resolved_at = case when :resolved then now() end
                where id = :comment and document_id = :document and parent_id is null""")
            .param("resolved", body.resolved())
            .param("comment", comment)
            .param("document", document)
            .update());
    bus.publish(Signal.comments(document));
  }

  private void requireEditor(UUID document, SignedIn user) {
    if (!documents.require(document, user).canEdit()) {
      throw Problem.forbidden("You can read this document but not comment on it");
    }
  }

  private static void found(int rows) {
    if (rows == 0) {
      throw Problem.notFound("This comment doesn't exist");
    }
  }
}
