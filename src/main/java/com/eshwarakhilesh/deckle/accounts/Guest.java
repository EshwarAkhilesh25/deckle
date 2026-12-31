package com.eshwarakhilesh.deckle.accounts;

import java.util.List;

/** An account for everybody, where DEMO_ACCOUNTS is on. Its password is public, so no secret. */
public record Guest(String name, String email, String password) {
  public static final List<Guest> ALL =
      List.of(
          new Guest("Eshwar", "eshwar@example.com", "demo-password"),
          new Guest("Akhilesh", "akhilesh@example.com", "demo-password"));
}
