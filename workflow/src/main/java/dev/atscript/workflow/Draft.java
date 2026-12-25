package dev.atscript.workflow;

import dev.atscript.AtDef;
import dev.atscript.AtNode;
import dev.atscript.ValidatorPlugin;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The check of a form that is filled in half: only what is there has to be right. */
final class Draft implements ValidatorPlugin {
  private static final String MIN_LENGTH = "expect.minLength";

  private final Map<AtNode, AtNode> growing = new ConcurrentHashMap<>();

  @Override
  public Boolean check(Context context, AtNode type, Object value) {
    if (value == null || "".equals(value) || Boolean.FALSE.equals(value)) {
      return empty(type.type(), value) ? true : null;
    }
    // (rows may still be missing)
    return value instanceof List && type.metadata().containsKey(MIN_LENGTH)
        ? context.validate(
            growing.computeIfAbsent(type, list -> list.without(MIN_LENGTH)), value)
        : null;
  }

  /** Whether a form sends the value for a field nobody filled in. */
  private static boolean empty(AtDef type, Object value) {
    if (type.kind() == AtDef.Kind.UNION) {
      return type.items().stream().anyMatch(item -> empty(item.type(), value));
    }
    if (type.kind() != AtDef.Kind.FINAL) {
      return false;
    }
    boolean yesOrNo = "boolean".equals(type.designType());
    return value == null
        || (value instanceof Boolean
            ? yesOrNo
            // (decimals and longs are texts)
            : !yesOrNo && !"number".equals(type.designType()));
  }
}
