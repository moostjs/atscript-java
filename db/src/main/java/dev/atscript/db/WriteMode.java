package dev.atscript.db;

/** How a written row relates to the stored one. */
enum WriteMode {
  INSERT,
  /** The whole row anew. */
  REPLACE,
  /** Only what it names. */
  PATCH
}
