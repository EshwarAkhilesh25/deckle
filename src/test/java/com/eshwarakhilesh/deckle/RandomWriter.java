package com.eshwarakhilesh.deckle;

import com.eshwarakhilesh.deckle.text.Id;
import com.eshwarakhilesh.deckle.text.Op;
import com.eshwarakhilesh.deckle.text.SharedText;
import com.eshwarakhilesh.deckle.text.Span;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/** One person with their own copy of a text, making edits like an editor would. */
public class RandomWriter {
  private static final String[] WORDS = {"ink ", "paper ", "rag", "\n", "fold ", "\ud83d\udcdc", "नमस्ते ", "a", "."};
  private static final String[] MARKS = {"bold", "italic", "strike", "code"};
  public final int site;
  public SharedText text;
  private final RandomGenerator random;

  public RandomWriter(int site, SharedText text, RandomGenerator random) {
    this.site = site;
    this.text = text;
    this.random = random;
  }

  public Op edit() {
    List<Id> letters = letters();
    int kind = random.nextInt(10);
    if (kind < 6 || letters.size() < 2) {
      int at = random.nextInt(letters.size());
      return insert(at == 0 ? null : letters.get(at - 1), WORDS[random.nextInt(WORDS.length)], random.nextInt(4) == 0 ? Map.of("bold", true) : Map.of());
    }
    int from = random.nextInt(letters.size() - 1);
    int to = Math.min(letters.size(), from + 1 + random.nextInt(8));
    List<Span> spans = spans(letters.subList(from, to));
    if (kind < 8) {
      return done(new Op.Delete(spans));
    }
    Map<String, Object> marks = new HashMap<>();
    marks.put(MARKS[random.nextInt(MARKS.length)], random.nextBoolean() ? true : null);
    if (random.nextInt(3) == 0) {
      marks.put("header", 1 + random.nextInt(3));
    }
    return done(new Op.Format(new Id(text.clock() + 1, site), spans, marks));
  }

  public Op insert(Id after, String content, Map<String, Object> marks) {
    return done(new Op.Insert(new Id(text.clock() + 1, site), after, content, marks));
  }

  private Op done(Op op) {
    text.check(op, site);
    text.apply(op);
    return op;
  }

  /** The visible characters. The last one is always the final line break. */
  public List<Id> letters() {
    List<Id> letters = new ArrayList<>();
    for (Span span : text.visible()) {
      for (int i = 0; i < span.length(); i++) {
        letters.add(new Id(span.counter() + i, span.site()));
      }
    }
    return letters;
  }

  static List<Span> spans(List<Id> ids) {
    List<Span> spans = new ArrayList<>();
    for (Id id : ids) {
      Span last = spans.isEmpty() ? null : spans.getLast();
      if (last != null && last.site() == id.site() && last.counter() + last.length() == id.counter()) {
        spans.set(spans.size() - 1, new Span(last.counter(), last.site(), last.length() + 1));
      } else {
        spans.add(new Span(id.counter(), id.site(), 1));
      }
    }
    return spans;
  }
}
