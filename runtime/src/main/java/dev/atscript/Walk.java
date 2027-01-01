package dev.atscript;

import dev.atscript.AtDef.Kind;
import dev.atscript.Checks.Bound;
import dev.atscript.ValidatorOptions.Partial;
import dev.atscript.ValidatorOptions.UnknownProps;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One validation that collects errors. Follows the TypeScript validator step by step: the errors,
 * their order and what the error limit cuts are the same.
 */
final class Walk implements ValidatorPlugin.Context {
  /** Wasted union branches after which nested unions are decided once per value and path. */
  private static final int WASTE_BEFORE_MEMO = 16;

  private static final int CLIP = 100;

  /** The most branches the text about a union names. */
  private static final int MAX_NAMED = 10;

  /** They say that a value is of another type, or not the literal. */
  private static final Set<String> MISMATCHES =
      Set.of("TYPE", "TYPE_ARRAY", "TYPE_OBJECT", "TYPE_DECIMAL", "TYPE_LONG", "LITERAL");

  /** What a nested union came to for one value at one path. */
  private record Outcome(
      AtNode union, String path, AtNode item, List<ValidationError> errors, List<Object> strips) {}

  private final Validator validator;
  private final ValidatorOptions options;
  private final Object context;
  private final boolean plain;
  private final Map<AtNode, AtNode> replaced = new IdentityHashMap<>();

  /** The errors of each open level; null for a level without any. */
  private final ArrayList<List<ValidationError>> levels = new ArrayList<>();

  private final ArrayList<String> path = new ArrayList<>();
  private List<ValidationError> errors = new ArrayList<>();
  private boolean limitExceeded;
  private Map<Object, List<Outcome>> memo;
  private int unionDepth;
  private int nestedFailures;
  private int wasted;
  private final List<Object> strips = new ArrayList<>();

  Walk(Validator validator, Object context) {
    this.validator = validator;
    this.options = validator.options;
    this.context = context;
    this.plain = options.plugins.isEmpty() && options.replace == null;
  }

  /** Whether the value is valid. Nothing is removed from it. */
  boolean passes(Object value) {
    return safe(validator.type, value);
  }

  List<ValidationError> run(Object value) {
    boolean passed = safe(validator.type, value);
    if (passed) {
      if (!validator.options.checkOnly) {
        Validator.strip(strips);
      }
      return List.of();
    }
    if (memo != null) {
      errors = detailsOnce(errors, new IdentityHashMap<>());
    }
    if (errors.isEmpty()) {
      error("Invalid value");
    }
    return List.copyOf(errors);
  }

  // Errors and paths

  @Override
  public String path() {
    return path.isEmpty() ? "" : String.join(".", path);
  }

  private void push(String name) {
    path.add(name);
    levels.add(null);
  }

  private void pop(boolean keep) {
    path.remove(path.size() - 1);
    List<ValidationError> popped = levels.remove(levels.size() - 1);
    if (keep && popped != null) {
      reportAll(popped);
    }
  }

  private boolean report(ValidationError error) {
    List<ValidationError> level = errors;
    if (!levels.isEmpty()) {
      int last = levels.size() - 1;
      level = levels.get(last);
      if (level == null) {
        level = new ArrayList<>();
        levels.set(last, level);
      }
    }
    level.add(error);
    if (level.size() >= options.errorLimit) {
      limitExceeded = true;
      return true;
    }
    return false;
  }

  private void reportAll(List<ValidationError> errors) {
    for (ValidationError error : errors) {
      if (report(error)) {
        break;
      }
    }
  }

  private ValidationError builtin(
      String code,
      Map<String, Object> params,
      String custom,
      String at,
      List<ValidationError> details) {
    String text = custom != null ? custom : Messages.format(Messages.template(code), params);
    return builtin(code, params, custom, text, at, details);
  }

  /** {@code text}: its default one, where that is not the template of the code with the params. */
  private ValidationError builtin(
      String code,
      Map<String, Object> params,
      String custom,
      String text,
      String at,
      List<ValidationError> details) {
    String message = custom != null ? custom : text;
    ValidationError error =
        new ValidationError(
            at == null || at.isEmpty() ? path() : at,
            message,
            code,
            params,
            custom != null,
            details == null || details.isEmpty() ? null : details);
    report(error);
    return error;
  }

  private boolean fail(String code, String custom, Object... params) {
    Map<String, Object> map = new LinkedHashMap<>();
    for (int i = 0; i < params.length; i += 2) {
      map.put((String) params[i], params[i + 1]);
    }
    builtin(code, map, custom, null, null);
    return false;
  }

  private boolean mismatch(AtNode node, String code, Object... params) {
    return fail(code, node.checks().expectMessage, params);
  }

  /** (null is told as such: the name of its type is {@code object}) */
  private boolean wrongType(AtNode node, String code, Object value, String expected) {
    Map<String, Object> params = new LinkedHashMap<>();
    if (expected != null) {
      params.put("expected", expected);
    }
    params.put("actual", Js.typeOf(value));
    Map<String, Object> told = params;
    if (value == null) {
      told = new LinkedHashMap<>(params);
      told.put("actual", "null");
    }
    String text = Messages.format(Messages.template(code), told);
    builtin(code, params, node.checks().expectMessage, text, null, null);
    return false;
  }

  private boolean required(AtNode node) {
    Checks c = node.checks();
    return fail(
        "boolean".equals(node.def.designType) ? "REQUIRED_CHECKED" : "REQUIRED",
        c.requiredMessage != null ? c.requiredMessage : c.expectMessage);
  }

  private static String clip(String s) {
    return s.length() > CLIP ? s.substring(0, CLIP) + "\u2026" : s;
  }

  // What plugins see

  @Override
  public ValidatorOptions options() {
    return options;
  }

  @Override
  public AtNode root() {
    return validator.type;
  }

  @Override
  public Object context() {
    return context;
  }

  @Override
  public boolean validate(AtNode type, Object value) {
    int kept = strips.size();
    boolean passed = annotated(type, value);
    if (!passed) {
      drop(kept);
    }
    return passed;
  }

  @Override
  public boolean validateAt(String name, AtNode type, Object value) {
    int kept = strips.size();
    push(name);
    boolean passed = safe(type, value);
    pop(!passed);
    if (!passed) {
      drop(kept);
    }
    return passed;
  }

  @Override
  public void error(String message) {
    error(message, null, null, Map.of(), null);
  }

  @Override
  public void error(
      String message,
      String at,
      String code,
      Map<String, Object> params,
      List<ValidationError> details) {
    report(
        new ValidationError(
            at == null || at.isEmpty() ? path() : at,
            message,
            code == null ? "CUSTOM" : code,
            params == null ? Map.of() : params,
            code == null,
            details == null || details.isEmpty() ? null : details));
  }

  // The walk

  private boolean safe(AtNode node, Object value) {
    if (limitExceeded) {
      return false;
    }
    if (options.replace != null) {
      AtNode original = node;
      node = replaced.computeIfAbsent(original, n -> options.replace.apply(n, path()));
    }
    boolean missing = value == null || value == Undefined.INSTANCE;
    if (node.optional && missing) {
      if (value == null && node.checks().required && !Validator.acceptsNull(node)) {
        return required(node);
      }
      return true;
    }
    for (ValidatorPlugin plugin : options.plugins) {
      Boolean decided = plugin.check(this, node, value);
      if (decided != null) {
        return decided;
      }
    }
    if (missing && node.checks().required) {
      levels.add(null);
      boolean passed = annotated(node, value);
      levels.remove(levels.size() - 1);
      if (passed) {
        return true;
      }
      limitExceeded = false;
      return required(node);
    }
    return annotated(node, value);
  }

  private boolean annotated(AtNode node, Object value) {
    return switch (node.def.kind) {
      case FINAL -> node.def.phantom || primitive(node, value);
      case OBJECT -> object(node, value);
      case ARRAY -> array(node, value);
      case UNION -> union(node, value);
      case INTERSECTION -> {
        for (AtNode item : node.def.items) {
          if (!safe(item, value)) {
            yield false;
          }
        }
        yield true;
      }
      case TUPLE -> tuple(node, value);
    };
  }

  private boolean primitive(AtNode node, Object value) {
    AtDef def = node.def;
    if (def.literal != null) {
      return Js.same(def.literal, value)
          || mismatch(
              node, "LITERAL", "expected", def.literal, "actual", clip(Js.string(value)));
    }
    switch (def.designType) {
      case "never":
        return fail("NEVER", null);
      case "any":
        return value != Undefined.INSTANCE
            || wrongType(node, "TYPE", value, "unknown");
      case "string":
        return value instanceof String s
            ? string(node.checks(), s)
            : wrongType(node, "TYPE", value, "string");
      case "number":
        if (!(value instanceof Number n)) {
          return wrongType(node, "TYPE", value, "number");
        }
        if (!Double.isFinite(n.doubleValue())) {
          return mismatch(node, "NOT_FINITE", "actual", Js.number(n.doubleValue()));
        }
        return number(node.checks(), n);
      case "boolean":
        return value instanceof Boolean b
            ? bool(node.checks(), b)
            : wrongType(node, "TYPE", value, "boolean");
      case "undefined":
        return value == Undefined.INSTANCE
            || wrongType(node, "TYPE", value, "undefined");
      case "null":
        return value == null || wrongType(node, "TYPE", value, "null");
      case "decimal":
        if (!(value instanceof String s)) {
          return wrongType(node, "TYPE_DECIMAL", value, null);
        }
        return Validator.isDecimal(s) || mismatch(node, "DECIMAL_FORMAT", "value", clip(s));
      case "long":
        if (!(value instanceof String s)) {
          return wrongType(node, "TYPE_LONG", value, null);
        }
        return Validator.isLong(s) || mismatch(node, "LONG_FORMAT", "value", clip(s));
      default:
        throw new IllegalStateException("Unknown type \"" + def.designType + "\"");
    }
  }

  private boolean string(Checks c, String s) {
    if (c.required && Js.blank(s)) {
      return fail("REQUIRED", c.requiredMessage);
    }
    if (!size("MIN_LENGTH", c.minLength, "MAX_LENGTH", c.maxLength, s.length())) {
      return false;
    }
    for (Checks.PatternCheck p : c.patterns) {
      if (!p.regex().test(s)) {
        if (p.code() != null) {
          return fail(p.code(), null);
        }
        return p.flags() == null
            ? fail("PATTERN", p.message(), "pattern", p.pattern())
            : fail("PATTERN", p.message(), "pattern", p.pattern(), "flags", p.flags());
      }
    }
    return true;
  }

  private boolean size(String minCode, Bound min, String maxCode, Bound max, int size) {
    if (min != null && size < min.value()) {
      return fail(minCode, min.message(), "min", min.limit(), "actual", size);
    }
    if (max != null && size > max.value()) {
      return fail(maxCode, max.message(), "max", max.limit(), "actual", size);
    }
    return true;
  }

  private boolean number(Checks c, Number n) {
    double d = n.doubleValue();
    if (c.integer && d % 1 != 0) {
      return fail("INT", c.integerMessage, "actual", n);
    }
    if (c.min != null && d < c.min.value()) {
      return fail("MIN", c.min.message(), "min", c.min.limit(), "actual", n);
    }
    if (c.max != null && d > c.max.value()) {
      return fail("MAX", c.max.message(), "max", c.max.limit(), "actual", n);
    }
    if (c.exclusiveMin != null && d <= c.exclusiveMin.value()) {
      return fail(
          "EXCLUSIVE_MIN", c.exclusiveMin.message(), "min", c.exclusiveMin.limit(), "actual", n);
    }
    if (c.exclusiveMax != null && d >= c.exclusiveMax.value()) {
      return fail(
          "EXCLUSIVE_MAX", c.exclusiveMax.message(), "max", c.exclusiveMax.limit(), "actual", n);
    }
    return true;
  }

  private boolean bool(Checks c, boolean value) {
    return value || !c.required || fail("REQUIRED_CHECKED", c.requiredMessage);
  }

  private boolean tuple(AtNode node, Object value) {
    AtNode[] items = node.def.items;
    if (!(value instanceof List<?> list) || list.size() != items.length) {
      return mismatch(node, "TUPLE_LENGTH", "length", items.length);
    }
    for (int i = 0; i < items.length; i++) {
      push(Integer.toString(i));
      boolean passed = safe(items[i], list.get(i));
      pop(!passed);
      if (!passed) {
        return false;
      }
    }
    return true;
  }

  private boolean array(AtNode node, Object value) {
    if (!(value instanceof List<?> list)) {
      return wrongType(node, "TYPE_ARRAY", value, null);
    }
    if (!items(node.checks(), list, node.def.of)) {
      return false;
    }
    boolean passed = true;
    for (int i = 0; i < list.size(); i++) {
      push(Integer.toString(i));
      if (safe(node.def.of, list.get(i))) {
        pop(false);
      } else {
        passed = false;
        pop(true);
        if (limitExceeded) {
          return false;
        }
      }
    }
    return passed;
  }

  private boolean items(Checks c, List<?> list, AtNode of) {
    if (!size("MIN_ITEMS", c.minLength, "MAX_ITEMS", c.maxLength, list.size())) {
      return false;
    }
    if (c.uniqueItems) {
      Set<String> seen = new HashSet<>();
      String[] keys = Validator.arrayKeys(of);
      for (int i = 0; i < list.size(); i++) {
        String key = Validator.itemKey(list.get(i), keys);
        if (key != null && !seen.add(key)) {
          push(Integer.toString(i));
          fail("UNIQUE_ITEMS", c.uniqueItemsMessage);
          pop(true);
          return false;
        }
      }
    }
    return true;
  }

  /** The skipped properties of the object at the current path. */
  private Set<String> skipHere() {
    if (options.skip.isEmpty()) {
      return null;
    }
    String prefix = path.isEmpty() ? "" : path() + ".";
    Set<String> here = new HashSet<>();
    for (String skipped : options.skip) {
      if (skipped.startsWith(prefix)) {
        here.add(skipped.substring(prefix.length()));
      }
    }
    return here;
  }

  /** How many keys of an object the result keeps. */
  static int keptKeys(AtNode shape, Map<String, Object> map, ValidatorOptions o, Set<String> skip) {
    if (shape.def.kind != Kind.OBJECT || Checks.unknownProps(shape, o) == UnknownProps.IGNORE) {
      return map.size();
    }
    int count = 0;
    for (String key : map.keySet()) {
      AtNode prop = shape.def.byName.get(key);
      boolean kept = (prop != null && !prop.def.phantom) || (skip != null && skip.contains(key));
      for (int i = 0; !kept && i < shape.def.patterns.length; i++) {
        kept = shape.def.patterns[i].regex.test(key);
      }
      count += kept ? 1 : 0;
    }
    return count;
  }

  private boolean keyCount(Checks c, Map<String, Object> map, AtNode shape, Set<String> skip) {
    return (c.minKeys == null && c.maxKeys == null)
        || size("MIN_KEYS", c.minKeys, "MAX_KEYS", c.maxKeys, keptKeys(shape, map, options, skip));
  }

  private boolean object(AtNode node, Object value) {
    if (!(value instanceof Map<?, ?>)) {
      return wrongType(node, "TYPE_OBJECT", value, null);
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> map = (Map<String, Object>) value;
    AtDef def = node.def;
    Set<String> skip = skipHere();
    boolean passed = keyCount(node.checks(), map, node, skip);
    if (!passed && limitExceeded) {
      return false;
    }
    boolean partial =
        options.partial == Partial.DEEP
            || (options.partial == Partial.TOP && path.isEmpty())
            || (options.partialIf != null && options.partialIf.test(node, path()));
    for (int i = 0; i < def.names.length; i++) {
      String name = def.names[i];
      if (def.props[i].def.phantom || (skip != null && skip.contains(name))) {
        continue;
      }
      Object item = map.getOrDefault(name, Undefined.INSTANCE);
      if (partial && item == Undefined.INSTANCE) {
        continue;
      }
      push(name);
      if (safe(def.props[i], item)) {
        pop(false);
      } else {
        passed = false;
        pop(true);
        if (limitExceeded) {
          return false;
        }
      }
    }
    UnknownProps unknown = Checks.unknownProps(node, options);
    if (unknown == UnknownProps.IGNORE && def.patterns.length == 0) {
      return passed;
    }
    List<String> toStrip = new ArrayList<>();
    for (String key : Js.keys(map)) {
      AtNode known = def.byName.get(key);
      if ((known != null && !known.def.phantom) || (skip != null && skip.contains(key))) {
        continue;
      }
      List<AtNode> matched = new ArrayList<>();
      for (AtDef.PropPattern pattern : def.patterns) {
        if (pattern.regex.test(key)) {
          matched.add(pattern.node);
        }
      }
      if (matched.isEmpty()) {
        if (unknown == UnknownProps.STRIP) {
          toStrip.add(key);
        } else if (unknown == UnknownProps.ERROR) {
          push(key);
          fail("UNEXPECTED_PROPERTY", null, "property", clip(key));
          pop(true);
          if (limitExceeded) {
            return false;
          }
          passed = false;
        }
      } else if (!patternProp(key, map.get(key), matched)) {
        passed = false;
        if (limitExceeded) {
          return false;
        }
      }
    }
    if (passed) {
      for (String key : toStrip) {
        strips.add(map);
        strips.add(key);
      }
    }
    return passed;
  }

  private boolean patternProp(String key, Object value, List<AtNode> matched) {
    push(key);
    int kept = strips.size();
    for (AtNode node : matched) {
      if (safe(node, value)) {
        pop(false);
        return true;
      }
      drop(kept);
      levels.set(levels.size() - 1, null);
      limitExceeded = false;
    }
    // (once more, for the errors of the first)
    safe(matched.get(0), value);
    pop(true);
    return false;
  }

  private void drop(int kept) {
    if (strips.size() > kept) {
      strips.subList(kept, strips.size()).clear();
    }
  }

  // Unions

  private boolean union(AtNode node, Object value) {
    AtNode[] items = node.def.items;
    if (plain) {
      // (a literal that matches after literals that do not: no errors to make)
      for (AtNode item : items) {
        if (item.optional || item.def.literal == null || item.def.phantom) {
          break;
        }
        if (Js.same(item.def.literal, value)) {
          return true;
        }
      }
    }
    boolean structured = value instanceof Map || value instanceof List;
    boolean nested = false;
    String at = null;
    if (unionDepth > 0) {
      if (structured) {
        if (memo != null) {
          at = path();
          Outcome known = decided(node, value, at);
          if (known != null) {
            if (known.errors != null) {
              reportAll(known.errors);
              return false;
            }
            strips.addAll(known.strips);
            return constraints(node, known.item, value);
          }
        }
        nested = true;
      }
    } else {
      wasted = 0;
    }
    int kept = strips.size();
    List<ValidationError> details = null;
    int[] starts = structured ? new int[items.length + 1] : null;
    for (int i = 0; i < items.length; i++) {
      levels.add(null);
      int failures = nestedFailures;
      unionDepth++;
      boolean passed = safe(items[i], value);
      unionDepth--;
      List<ValidationError> branch = levels.remove(levels.size() - 1);
      if (passed) {
        if (at != null) {
          decide(node, value, at, kept, items[i], null);
        }
        return constraints(node, items[i], value);
      }
      drop(kept);
      limitExceeded = false;
      if (nestedFailures != failures && ++wasted == WASTE_BEFORE_MEMO && memo == null) {
        memo = new IdentityHashMap<>();
      }
      if (nested) {
        nestedFailures++;
      }
      if (branch != null) {
        if (details == null) {
          details = branch;
        } else {
          details.addAll(branch);
        }
      }
      if (starts != null) {
        starts[i + 1] = details == null ? 0 : details.size();
      }
    }
    List<ValidationError> reported = discriminated(node, value, details, starts);
    if (reported == null) {
      reported = nullable(node, value, details, starts);
    }
    if (reported == null) {
      reported = List.of(unionError(node, details));
    }
    if (at != null) {
      decide(node, value, at, kept, null, reported);
    }
    return false;
  }

  /** Says which one rule the value broke, else what the union allows. */
  private ValidationError unionError(AtNode node, List<ValidationError> details) {
    AtNode[] items = node.def.items;
    List<String> branches = new ArrayList<>();
    List<String> allowed = new ArrayList<>();
    for (int i = 0; i < items.length; i++) {
      AtDef def = items[i].def;
      String name = "[" + (def.kind == Kind.FINAL ? def.designType : def.kind.wire) + "(" + i + ")]";
      branches.add(name);
      if (!literals(items[i], allowed)) {
        allowed.add(name);
      }
    }
    String text = brokenRule(details);
    if (text == null) {
      String names =
          allowed.size() > MAX_NAMED
              ? String.join(", ", allowed.subList(0, MAX_NAMED)) + ", \u2026"
              : String.join(", ", allowed);
      text = Messages.format(Messages.template("UNION"), Map.of("expected", names));
    }
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("expected", String.join(", ", branches));
    return builtin("UNION", params, node.checks().expectMessage, text, null, details);
  }

  /** Adds a literal, null or all of a union of these by value; false, and nothing, for others. */
  private static boolean literals(AtNode node, List<String> out) {
    AtDef def = node.def;
    if (def.kind == Kind.UNION) {
      int before = out.size();
      for (AtNode item : def.items) {
        if (!literals(item, out)) {
          out.subList(before, out.size()).clear();
          return false;
        }
      }
      return true;
    }
    if (def.literal == null) {
      return "null".equals(def.designType) && out.add("null");
    }
    return out.add(def.literal instanceof String s ? "\"" + s + "\"" : Js.string(def.literal));
  }

  /**
   * The text of the one rule a value broke in the only branch of its type: all other errors say that
   * the value itself is of another type.
   */
  private String brokenRule(List<ValidationError> details) {
    String at = path();
    ValidationError rule = null;
    for (ValidationError error : details == null ? List.<ValidationError>of() : details) {
      if (error.path().equals(at) && MISMATCHES.contains(error.code())) {
        continue;
      }
      if (rule != null) {
        return null;
      }
      rule = error;
    }
    return rule != null
            && rule.path().equals(at)
            && !rule.custom()
            && !rule.code().equals("UNION")
        ? rule.message()
        : null;
  }

  /** The errors told by the union's discriminator, reported; null when it has none. */
  private List<ValidationError> discriminated(
      AtNode node, Object value, List<ValidationError> details, int[] starts) {
    if (!(value instanceof Map<?, ?> map)) {
      return null;
    }
    Discriminator disc = node.def.discriminator();
    if (disc == Discriminator.NONE) {
      return null;
    }
    Object tag = map.containsKey(disc.property) ? map.get(disc.property) : Undefined.INSTANCE;
    if (tag == Undefined.INSTANCE
        && (options.partial == Partial.DEEP
            || (options.partial == Partial.TOP && path.isEmpty())
            || options.partialIf != null)) {
      return null;
    }
    int picked = disc.pick(tag);
    if (picked >= 0) {
      return branchErrors(details, starts, disc.branches[picked]);
    }
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("property", disc.property);
    params.put("allowed", List.of(disc.literals));
    params.put("actual", clip(Js.string(tag)));
    String at = path.isEmpty() ? disc.property : path() + "." + disc.property;
    return List.of(
        builtin("UNION_DISCRIMINATOR", params, node.checks().expectMessage, at, null));
  }

  /** The errors of {@code T} for a value of its kind in {@code T | null}, reported; else null. */
  private List<ValidationError> nullable(
      AtNode node, Object value, List<ValidationError> details, int[] starts) {
    if (starts == null) {
      return null;
    }
    AtNode[] items = node.def.items;
    int index = -1;
    for (int i = 0; i < items.length; i++) {
      if ("null".equals(items[i].def.designType)) {
        continue;
      }
      if (index >= 0) {
        return null;
      }
      index = i;
    }
    if (index < 0) {
      return null;
    }
    Kind kind = items[index].def.kind;
    boolean alike =
        value instanceof List ? kind == Kind.ARRAY || kind == Kind.TUPLE : kind == Kind.OBJECT;
    return alike ? branchErrors(details, starts, index) : null;
  }

  private List<ValidationError> branchErrors(
      List<ValidationError> details, int[] starts, int index) {
    if (details == null || starts[index] == starts[index + 1]) {
      return null;
    }
    List<ValidationError> branch =
        new ArrayList<>(details.subList(starts[index], starts[index + 1]));
    reportAll(branch);
    return branch;
  }

  /** The constraints written on a union apply to the value its branch matched. */
  private boolean constraints(AtNode union, AtNode branch, Object value) {
    Checks c = union.checks();
    if (c.empty || branch.def.literal != null) {
      return true;
    }
    if (value instanceof String s) {
      return string(c, s);
    }
    if (value instanceof Number n) {
      return number(c, n);
    }
    if (value instanceof Boolean b) {
      return bool(c, b);
    }
    if (value instanceof List<?> list) {
      return items(c, list, Validator.elementType(branch));
    }
    if (value instanceof Map<?, ?>) {
      @SuppressWarnings("unchecked")
      Map<String, Object> map = (Map<String, Object>) value;
      return keyCount(c, map, branch, skipHere());
    }
    return true;
  }

  private Outcome decided(AtNode union, Object value, String at) {
    for (Outcome outcome : memo.getOrDefault(value, List.of())) {
      if (outcome.union == union && outcome.path.equals(at)) {
        return outcome;
      }
    }
    return null;
  }

  private void decide(
      AtNode union, Object value, String at, int kept, AtNode item, List<ValidationError> errors) {
    List<Object> own = List.copyOf(strips.subList(kept, strips.size()));
    memo.computeIfAbsent(value, v -> new ArrayList<>())
        .add(new Outcome(union, at, item, errors, own));
  }

  /** Keeps the details of an error reported in several places at the first of them only. */
  private static List<ValidationError> detailsOnce(
      List<ValidationError> errors, Map<ValidationError, Boolean> seen) {
    List<ValidationError> out = new ArrayList<>(errors.size());
    for (ValidationError error : errors) {
      if (error.details() == null) {
        out.add(error);
      } else if (seen.put(error, true) != null) {
        out.add(error.withDetails(null));
      } else {
        out.add(error.withDetails(detailsOnce(error.details(), seen)));
      }
    }
    return out;
  }
}
