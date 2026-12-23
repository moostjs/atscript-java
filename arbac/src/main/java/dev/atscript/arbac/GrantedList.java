package dev.atscript.arbac;

import dev.atscript.AtNode;
import dev.atscript.db.QueryKind;
import dev.atscript.db.ReadRules;
import java.util.Map;

/** What a grant shows of a fixed list. The field that identifies a row is never hidden. */
final class GrantedList implements ReadRules {
  private final AtNode type;
  private final Grant grant;

  GrantedList(AtNode type, Grant grant) {
    this.type = type;
    this.grant = grant;
  }

  @Override
  public boolean visible(String path) {
    AtNode field = type.prop(path);
    return field != null && field.meta("meta.id") != null || grant.projection().allows(path);
  }

  @Override
  public Map<String, Object> scope() {
    return grant.filter();
  }

  @Override
  public String controls(QueryKind kind, Map<String, Object> controls) {
    GrantedReads.gates(grant, controls);
    return null;
  }
}
