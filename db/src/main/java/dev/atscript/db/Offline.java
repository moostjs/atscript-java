package dev.atscript.db;

import dev.atscript.AtNode;
import java.util.List;

/**
 * What a client may keep of the rows it gets, for the time without a network ({@code
 * @db.http.offline}): {@link #SEEN} the answers it has seen, {@link #ALL} the whole table too. Where
 * nothing may be kept it is null.
 */
final class Offline {
  static final String SEEN = "seen";
  static final String ALL = "all";

  private Offline() {}

  /** What the model says; a whole table needs a key ({@code keyed}). */
  static String of(AtNode type, boolean keyed) {
    Object said = type.meta("db.http.offline");
    return said == null || Boolean.FALSE.equals(said) ? null : ALL.equals(said) && keyed ? ALL : SEEN;
  }

  /** Whether the rows of every table these are read from may be kept, those in between too. */
  static boolean allows(AtTable table, List<With> with) {
    for (With entry : with) {
      AtTable.Relation relation = table.relationNamed(entry.name());
      if (relation == null
          || relation.target().layout() == null
          || table.related(relation).offline() == null
          || relation.via() != null && of(relation.via().type(), true) == null
          || !allows(table.related(relation), entry.with())) {
        return false;
      }
    }
    return true;
  }
}
