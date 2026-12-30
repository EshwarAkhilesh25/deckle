package com.eshwarakhilesh.deckle.text;

import java.util.List;
import java.util.Map;

/** One edit. Operations refer to characters by id, never by position, so they can't go stale. */
public sealed interface Op {

  /** Puts text after a character, or at the very beginning if {@code after} is null. */
  record Insert(Id id, Id after, String text, Map<String, Object> marks) implements Op {}

  record Delete(List<Span> spans) implements Op {}

  /** Sets or, with a null value, removes marks such as bold. The later {@code id} wins. */
  record Format(Id id, List<Span> spans, Map<String, Object> marks) implements Op {}
}
