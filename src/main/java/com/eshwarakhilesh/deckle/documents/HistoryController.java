package com.eshwarakhilesh.deckle.documents;

import com.eshwarakhilesh.deckle.accounts.SignedIn;
import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The past of a document. Nothing is recorded for it: the change log already is the history. */
@RestController
@RequestMapping("/api/documents/{document}")
class HistoryController {
  private static final int PAGE = 2000;

  /** A stretch of writing without a long break. */
  record Session(
      long firstSeq,
      long lastSeq,
      OffsetDateTime startedAt,
      OffsetDateTime endedAt,
      String[] people) {}

  record Writer(int site, String name, int color) {}

  record PastChange(long seq, int site, OffsetDateTime createdAt, @JsonRawValue String ops) {}

  private final JdbcClient jdbc;
  private final DocumentService documents;

  HistoryController(JdbcClient jdbc, DocumentService documents) {
    this.jdbc = jdbc;
    this.documents = documents;
  }

  @GetMapping("/sessions")
  List<Session> sessions(@AuthenticationPrincipal SignedIn user, @PathVariable UUID document) {
    documents.require(document, user);
    return jdbc.sql(
            """
            with steps as (
              select seq, site, created_at,
                created_at - lag(created_at) over (order by seq) > interval '10 minutes' as pause
              from changes where document_id = :document),
            numbered as (
              select *, count(*) filter (where pause) over (order by seq) as session from steps)
            select min(n.seq) first_seq, max(n.seq) last_seq, min(n.created_at) started_at,
              max(n.created_at) ended_at, array_agg(distinct a.name) people
            from numbered n
            join sites s on s.document_id = :document and s.site = n.site
            join accounts a on a.id = s.account_id
            group by n.session order by first_seq desc limit 200""")
        .param("document", document)
        .query(
            (row, i) ->
                new Session(
                    row.getLong("first_seq"),
                    row.getLong("last_seq"),
                    row.getObject("started_at", OffsetDateTime.class),
                    row.getObject("ended_at", OffsetDateTime.class),
                    (String[]) row.getArray("people").getArray()))
        .list();
  }

  @GetMapping("/writers")
  List<Writer> writers(@AuthenticationPrincipal SignedIn user, @PathVariable UUID document) {
    documents.require(document, user);
    return jdbc.sql(
            """
            select s.site, a.name, s.color from sites s join accounts a on a.id = s.account_id
            where s.document_id = :document and s.received > 0 order by s.site""")
        .param("document", document)
        .query(Writer.class)
        .list();
  }

  /** All changes after one, a page at a time. The browser replays them with its own engine. */
  @GetMapping("/changes")
  List<PastChange> changes(
      @AuthenticationPrincipal SignedIn user,
      @PathVariable UUID document,
      @RequestParam(defaultValue = "0") long after) {
    documents.require(document, user);
    return jdbc.sql(
            """
            select seq, site, created_at, ops::text ops from changes
            where document_id = :document and seq > :after order by seq limit :page""")
        .param("document", document)
        .param("after", after)
        .param("page", PAGE)
        .query(PastChange.class)
        .list();
  }
}
