package com.eshwarakhilesh.deckle.text;

/**
 * Names one character forever. {@code site} is the browser tab that typed it and {@code counter}
 * is larger than every counter that tab had seen, so a character always sorts after whatever its
 * writer was looking at.
 */
public record Id(long counter, int site) implements Comparable<Id> {
  /** The line break that ends every document. It exists from the start and can't be removed. */
  public static final Id END = new Id(1, 0);

  static final Id ZERO = new Id(0, 0);

  @Override
  public int compareTo(Id other) {
    int order = Long.compare(counter, other.counter);
    return order != 0 ? order : Integer.compare(site, other.site);
  }
}
