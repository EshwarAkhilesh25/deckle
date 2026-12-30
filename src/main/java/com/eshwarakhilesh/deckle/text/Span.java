package com.eshwarakhilesh.deckle.text;

/** Characters one tab typed in a row: {@code length} ids starting with {@code counter}. */
public record Span(long counter, int site, int length) {}
