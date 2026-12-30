package com.eshwarakhilesh.deckle.documents;

public enum Role {
  VIEWER,
  EDITOR,
  OWNER;

  public boolean canEdit() {
    return this != VIEWER;
  }
}
