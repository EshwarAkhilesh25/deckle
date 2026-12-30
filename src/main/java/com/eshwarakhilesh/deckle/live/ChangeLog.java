package com.eshwarakhilesh.deckle.live;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.eshwarakhilesh.deckle.text.Op;
import com.eshwarakhilesh.deckle.text.SharedText;
import com.eshwarakhilesh.deckle.text.TextJson;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Reads and writes the list of changes that a document consists of. */
@Repository
class ChangeLog {
  /** Change number {@code n} of the tab {@code site}. */
  record Change(long seq, int site, long n, String ops) {}

  record Loaded(SharedText text, long seq, long snapshotSeq) {}

  record Site(int site, UUID accountId, int color, long received) {}

  private record Snapshot(long seq, String state) {}

  private final JdbcClient jdbc;

  ChangeLog(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  // ---------- reading ----------

  /** Rebuilds the document as it was after a change: the last full copy plus what came after. */
  Loaded load(UUID document, long upTo) {
    Snapshot snapshot =
        jdbc.sql(
                """
                select seq, state::text state from snapshots
                where document_id = :document and seq <= :upTo order by seq desc limit 1""")
            .param("document", document)
            .param("upTo", upTo)
            .query(Snapshot.class)
            .optional()
            .orElse(null);
    SharedText text =
        snapshot == null
            ? new SharedText()
            : TextJson.readState(TextJson.MAPPER.readTree(snapshot.state()));
    long from = snapshot == null ? 0 : snapshot.seq();
    long seq = from;
    for (Change change : after(document, from, upTo)) {
      TextJson.readOps(TextJson.MAPPER.readTree(change.ops())).forEach(text::apply);
      seq = change.seq();
    }
    return new Loaded(text, seq, from);
  }

  List<Change> after(UUID document, long seq, long upTo) {
    return jdbc.sql(
            """
            select seq, site, n, ops::text ops from changes
            where document_id = :document and seq > :seq and seq <= :upTo order by seq""")
        .param("document", document)
        .param("seq", seq)
        .param("upTo", upTo)
        .query(Change.class)
        .list();
  }

  Map<UUID, Long> heads(Collection<UUID> documents) {
    record Head(UUID id, long headSeq) {}
    return documents.isEmpty()
        ? Map.of()
        : jdbc
            .sql("select id, head_seq from documents where id in (:ids)")
            .param("ids", documents)
            .query(Head.class)
            .list()
            .stream()
            .collect(Collectors.toMap(Head::id, Head::headSeq));
  }

  String title(UUID document) {
    return jdbc.sql("select title from documents where id = :id")
        .param("id", document)
        .query(String.class)
        .single();
  }

  // ---------- writing ----------

  /** Makes every other server wait until this transaction ends, and returns the latest number. */
  long lockHead(UUID document) {
    return jdbc.sql("select head_seq from documents where id = :id for update")
        .param("id", document)
        .query(Long.class)
        .single();
  }

  Map<Integer, Site> sites(UUID document, Collection<Integer> sites) {
    return jdbc
        .sql(
            """
            select site, account_id, color, received from sites
            where document_id = :document and site in (:sites)""")
        .param("document", document)
        .param("sites", sites)
        .query(Site.class)
        .list()
        .stream()
        .collect(Collectors.toMap(Site::site, site -> site));
  }

  void append(UUID document, List<Change> changes) {
    jdbc.sql(
            """
            insert into changes (document_id, seq, site, n, ops)
            select :document, c.seq, c.site, c.n, c.ops::json
            from unnest(:seqs::bigint[], :sites::int[], :ns::bigint[], :ops::text[])
              as c(seq, site, n, ops)""")
        .param("document", document)
        .param("seqs", changes.stream().map(Change::seq).toArray(Long[]::new))
        .param("sites", changes.stream().map(Change::site).toArray(Integer[]::new))
        .param("ns", changes.stream().map(Change::n).toArray(Long[]::new))
        .param("ops", changes.stream().map(Change::ops).toArray(String[]::new))
        .update();
    jdbc.sql("update documents set head_seq = :seq, updated_at = now() where id = :document")
        .param("seq", changes.getLast().seq())
        .param("document", document)
        .update();
  }

  void received(UUID document, Map<Integer, Long> received) {
    jdbc.sql(
            """
            update sites s set received = r.n
            from unnest(:sites::int[], :ns::bigint[]) as r(site, n)
            where s.document_id = :document and s.site = r.site""")
        .param("document", document)
        .param("sites", received.keySet().toArray(Integer[]::new))
        .param("ns", received.values().toArray(Long[]::new))
        .update();
  }

  /** Numbers a new browser tab. All tabs of one person share a colour within a document. */
  @Transactional
  Site addSite(UUID document, UUID account) {
    int site =
        jdbc.sql(
                """
                update documents set next_site = next_site + 1 where id = :id
                returning next_site - 1""")
            .param("id", document)
            .query(Integer.class)
            .single();
    int color =
        jdbc.sql(
                """
                insert into sites (document_id, site, account_id, color)
                values (:document, :site, :account, coalesce(
                  (select min(color) from sites where document_id = :document
                    and account_id = :account),
                  (select count(distinct account_id) from sites where document_id = :document)))
                returning color""")
            .param("document", document)
            .param("site", site)
            .param("account", account)
            .query(Integer.class)
            .single();
    return new Site(site, account, color, 0);
  }

  void saveSnapshot(UUID document, long seq, String state) {
    jdbc.sql(
            """
            insert into snapshots (document_id, seq, state) values (:document, :seq, :state::json)
            on conflict do nothing""")
        .param("document", document)
        .param("seq", seq)
        .param("state", state)
        .update();
  }

  /** Updates the copy used for searching. An older copy never replaces a newer one. */
  void saveBody(UUID document, long seq, String body) {
    jdbc.sql(
            """
            update documents set body = :body, body_seq = :seq
            where id = :document and body_seq < :seq""")
        // The database refuses these two; for searching they don't matter.
        .param("body", new String(body.replace("\0", "").getBytes(UTF_8), UTF_8))
        .param("seq", seq)
        .param("document", document)
        .update();
  }

  static List<Op> ops(String json) {
    return TextJson.readOps(TextJson.MAPPER.readTree(json));
  }
}
