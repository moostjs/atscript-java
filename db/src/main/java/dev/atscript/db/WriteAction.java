package dev.atscript.db;

/** What a client does to the rows of a table. */
public enum WriteAction {
  INSERT,
  REPLACE,
  UPDATE,
  REMOVE
}
