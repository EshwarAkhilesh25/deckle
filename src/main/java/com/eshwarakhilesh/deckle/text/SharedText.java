package com.eshwarakhilesh.deckle.text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * A text that many people can change at once without a referee.
 *
 * <p>It is a replicated growable array (RGA). Every character has an id and remembers its place by
 * "after which character", and deleted characters leave an invisible marker behind. Two copies that
 * have applied the same operations are identical, in whatever order the operations arrived, as long
 * as each one came after those it builds on. docs/DESIGN.md explains why.
 *
 * <p>Characters typed in a row are kept together in one {@link Run}. {@code web/src/engine/text.ts}
 * is the same algorithm for the browser; both are checked against the same recorded cases.
 *
 * <p>Not safe for use by several threads.
 */
public final class SharedText {
  private static final int LONGEST_RUN = 4000;
  private static final SortedMap<String, Mark> PLAIN = new TreeMap<>();

  /** The value of a mark and the operation that set it. */
  record Mark(Object value, Id setBy) {}

  /** Neighbouring characters with neighbouring ids. Without text, it is a deleted run. */
  static final class Run {
    final long counter;
    final int site;
    int length;
    String text;
    SortedMap<String, Mark> marks;
    Run next;

    Run(long counter, int site, int length, String text, SortedMap<String, Mark> marks) {
      this.counter = counter;
      this.site = site;
      this.length = length;
      this.text = text;
      this.marks = marks;
    }

    long end() {
      return counter + length;
    }
  }

  private final Run head = new Run(0, 0, 0, null, PLAIN);
  private final Map<Integer, TreeMap<Long, Run>> bySite = new HashMap<>();
  private long clock;
  private int size;

  /** An empty document: nothing but its final line break. */
  public SharedText() {
    append(new Run(Id.END.counter(), Id.END.site(), 1, "\n", PLAIN));
  }

  private SharedText(List<Run> runs) {
    runs.forEach(this::append);
  }

  private Run last; // only used while loading

  private void append(Run run) {
    (last == null ? head : last).next = run;
    last = run;
    index(run);
    size += run.length;
    clock = Math.max(clock, run.end() - 1);
    run.marks.values().forEach(mark -> clock = Math.max(clock, mark.setBy().counter()));
  }

  private void index(Run run) {
    bySite.computeIfAbsent(run.site, site -> new TreeMap<>()).put(run.counter, run);
  }

  /** The largest counter in use. New operations start one above it. */
  public long clock() {
    return clock;
  }

  /** All characters including deleted ones, which is what a document costs to keep. */
  public int size() {
    return size;
  }

  // ---------- changes ----------

  /** Applies an operation. Applying it a second time changes nothing. */
  public void apply(Op op) {
    switch (op) {
      case Op.Insert insert -> insert(insert);
      case Op.Delete delete ->
          delete.spans().forEach(span -> eachRun(span, SharedText::markDeleted));
      case Op.Format format -> {
        clock = Math.max(clock, format.id().counter());
        format.spans().forEach(span -> eachRun(span, run -> format(run, format)));
      }
    }
  }

  private void insert(Op.Insert op) {
    Id id = op.id();
    if (find(id) != null) {
      return;
    }
    Run left = op.after() == null ? head : endingWith(op.after());
    boolean continues = left.site == id.site() && left.end() == id.counter();
    // Whatever follows with a larger id was typed at the same place by someone else, or belongs to
    // such text. Everyone skips it the same way, so everyone ends up with the same order.
    while (left.next != null && compare(left.next, id) > 0) {
      left = left.next;
      continues = false;
    }
    SortedMap<String, Mark> marks = initialMarks(op.marks());
    int length = op.text().length();
    if (continues
        && left.text != null
        && left.length + length <= LONGEST_RUN
        && left.marks.equals(marks)) {
      left.text += op.text();
      left.length += length;
    } else {
      Run run = new Run(id.counter(), id.site(), length, op.text(), marks);
      run.next = left.next;
      left.next = run;
      index(run);
    }
    size += length;
    clock = Math.max(clock, id.counter() + length - 1);
  }

  private static void markDeleted(Run run) {
    if (!isEnd(run)) {
      run.text = null;
      run.marks = PLAIN;
    }
  }

  private static void format(Run run, Op.Format op) {
    if (run.text == null) {
      return;
    }
    SortedMap<String, Mark> marks = new TreeMap<>(run.marks);
    op.marks()
        .forEach(
            (name, value) -> {
              Mark current = marks.get(name);
              if (current == null || current.setBy().compareTo(op.id()) < 0) {
                marks.put(name, new Mark(value, op.id()));
              }
            });
    run.marks = marks;
  }

  // ---------- checks ----------

  /**
   * Refuses operations that no honest editor sends: they would build on text that isn't there,
   * reuse an id, or claim to come from somebody else. Call it before {@link #apply}.
   */
  public void check(Op op, int site) {
    switch (op) {
      case Op.Insert insert -> {
        Id id = insert.id();
        require(id.site() == site, "The id belongs to another writer");
        require(!insert.text().isEmpty(), "An insertion needs text");
        TreeMap<Long, Run> own = bySite.get(site);
        require(
            own == null || own.lastEntry().getValue().end() <= id.counter(), "The id is not new");
        if (insert.after() != null) {
          require(find(insert.after()) != null, "The text to insert after doesn't exist");
          require(insert.after().compareTo(id) < 0, "The id must be larger than the one before");
          require(!insert.after().equals(Id.END), "Nothing can follow the final line break");
        }
      }
      case Op.Delete delete -> delete.spans().forEach(this::checkExists);
      case Op.Format format -> {
        require(format.id().site() == site, "The id belongs to another writer");
        format.spans().forEach(this::checkExists);
      }
    }
  }

  private void checkExists(Span span) {
    require(span.length() > 0, "A span can't be empty");
    long end = span.counter() + span.length();
    for (long at = span.counter(); at < end; ) {
      Run run = find(new Id(at, span.site()));
      require(run != null, "The text to change doesn't exist");
      at = run.end();
    }
  }

  private static void require(boolean condition, String message) {
    if (!condition) {
      throw new IllegalArgumentException(message);
    }
  }

  // ---------- finding things ----------

  private static int compare(Run run, Id id) {
    int order = Long.compare(run.counter, id.counter());
    return order != 0 ? order : Integer.compare(run.site, id.site());
  }

  private static boolean isEnd(Run run) {
    return run.counter == Id.END.counter() && run.site == Id.END.site();
  }

  private Run find(Id id) {
    TreeMap<Long, Run> runs = bySite.get(id.site());
    Map.Entry<Long, Run> entry = runs == null ? null : runs.floorEntry(id.counter());
    return entry != null && id.counter() < entry.getValue().end() ? entry.getValue() : null;
  }

  /** The run whose last character is this one, cutting a longer run in two if needed. */
  private Run endingWith(Id id) {
    Run run = Objects.requireNonNull(find(id), "unknown id");
    cut(run, id.counter() + 1);
    return run;
  }

  /** Shortens the run so that it ends before {@code counter}; the rest becomes a new run. */
  private void cut(Run run, long counter) {
    int keep = (int) (counter - run.counter);
    if (keep >= run.length) {
      return;
    }
    Run rest =
        new Run(
            counter,
            run.site,
            run.length - keep,
            run.text == null ? null : run.text.substring(keep),
            run.marks);
    rest.next = run.next;
    run.next = rest;
    run.length = keep;
    run.text = run.text == null ? null : run.text.substring(0, keep);
    index(rest);
  }

  private void eachRun(Span span, java.util.function.Consumer<Run> action) {
    long end = span.counter() + span.length();
    for (long at = span.counter(); at < end; ) {
      Run run = Objects.requireNonNull(find(new Id(at, span.site())), "unknown id");
      if (run.counter < at) {
        cut(run, at);
        run = run.next;
      }
      cut(run, end);
      action.accept(run);
      at = run.end();
    }
  }

  private static SortedMap<String, Mark> initialMarks(Map<String, Object> values) {
    if (values == null || values.isEmpty()) {
      return PLAIN;
    }
    SortedMap<String, Mark> marks = new TreeMap<>();
    // Set by nobody in particular, so every later formatting wins over it.
    values.forEach((name, value) -> marks.put(name, new Mark(value, Id.ZERO)));
    return marks;
  }

  // ---------- reading ----------

  /** The visible text, including the final line break. */
  @Override
  public String toString() {
    StringBuilder text = new StringBuilder();
    for (Run run = head.next; run != null; run = run.next) {
      if (run.text != null) {
        text.append(run.text);
      }
    }
    return text.toString();
  }

  /** The visible characters by id, in reading order. */
  public List<Span> visible() {
    List<Span> spans = new ArrayList<>();
    for (Run run = head.next; run != null; run = run.next) {
      if (run.text != null) {
        spans.add(new Span(run.counter, run.site, run.length));
      }
    }
    return spans;
  }

  /**
   * The runs in their longest possible form. How a copy is cut into runs depends on its past, this
   * form doesn't.
   */
  List<Run> runs() {
    List<Run> runs = new ArrayList<>();
    Run open = null;
    StringBuilder text = new StringBuilder();
    for (Run run = head.next; run != null; run = run.next) {
      if (open != null
          && open.site == run.site
          && open.end() == run.counter
          && (open.text == null) == (run.text == null)
          && open.marks.equals(run.marks)) {
        open.length += run.length;
      } else {
        close(open, text);
        open = new Run(run.counter, run.site, run.length, run.text, run.marks);
        runs.add(open);
      }
      if (run.text != null) {
        text.append(run.text);
      }
    }
    close(open, text);
    return runs;
  }

  private static void close(Run run, StringBuilder text) {
    if (run != null && run.text != null) {
      run.text = text.toString();
    }
    text.setLength(0);
  }

  static SharedText of(List<Run> runs) {
    return new SharedText(runs);
  }

  /** A short checksum of everything, equal in Java and in the browser for equal documents. */
  public String fingerprint() {
    int hash = 0x811c9dc5;
    for (Run run : runs()) {
      hash = mix(hash, run.counter + ":" + run.site + ":");
      hash = mix(hash, run.text == null ? "-" + run.length : run.text);
      for (Map.Entry<String, Mark> entry : run.marks.entrySet()) {
        Mark mark = entry.getValue();
        hash =
            mix(
                hash,
                "|" + entry.getKey() + "=" + mark.value()
                    + "@" + mark.setBy().counter() + "." + mark.setBy().site());
      }
      hash = mix(hash, "\n");
    }
    return "%08x".formatted(hash);
  }

  private static int mix(int hash, String text) {
    for (int i = 0; i < text.length(); i++) {
      hash = (hash ^ text.charAt(i)) * 0x01000193;
    }
    return hash;
  }
}
