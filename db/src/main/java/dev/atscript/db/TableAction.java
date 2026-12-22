package dev.atscript.db;

import dev.atscript.AtNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Something clients may do with a table or its rows beside reading and writing them, as {@code
 * /meta} describes it to them:
 *
 * <pre>{@code
 * TableAction.of(Level.ROW, "ship", "Ship")
 *     .path("/actions/ship")
 *     .fields("status")
 *     .refuse(order -> "paid".equals(order.string("status")) ? null : "Not paid yet")
 *     .build()
 * }</pre>
 */
public final class TableAction {
  /** What an action is about. */
  public enum Level {
    /** The table as a whole. */
    TABLE,
    /** One row. */
    ROW,
    /** Any number of rows. */
    ROWS
  }

  /** The most rows a request may name by a query, and how many are run at a time. */
  record QueryTarget(int maxRows, int batchSize) {}

  /** What a client asks before it runs the action: {@code type} is served here, or by {@code url}. */
  record Form(String name, AtNode type, String url) {}

  final String name;
  final Level level;

  /** What {@code /meta} says of it, but for where it is run. */
  final Map<String, Object> shown;

  /** Where it is run, below the table's own path; null when it is not run here. */
  final String path;

  final List<String> fields;
  final Function<ActionRow, String> refuse;
  final boolean skips;
  final int maxIds;
  final QueryTarget queryTarget;
  final boolean batches;
  final boolean loads;
  final Form form;

  private TableAction(Builder from) {
    this.name = from.name;
    this.level = from.level;
    this.shown = from.shown;
    this.path = from.path;
    this.fields = List.copyOf(from.fields);
    this.refuse = from.refuse;
    this.skips = from.skips;
    this.maxIds = from.maxIds;
    this.queryTarget = from.queryTarget;
    this.batches = from.batches;
    this.loads = from.loads;
    this.form = from.form;
  }

  /** {@code name} is what programs call it, {@code label} what people read. */
  public static Builder of(Level level, String name, String label) {
    return new Builder(level, name, label);
  }

  public String name() {
    return name;
  }

  public Level level() {
    return level;
  }

  /** The most rows a query may name; one that wants them all at once takes no more than its ids. */
  int maxRows() {
    return batches ? queryTarget.maxRows : Math.min(queryTarget.maxRows, maxIds);
  }

  /** The entry of {@code /meta}, for a table served at {@code httpPath}. */
  Map<String, Object> meta(String httpPath) {
    Map<String, Object> out = new LinkedHashMap<>(shown);
    if (path != null) {
      out.put("value", httpPath + path);
    }
    return out;
  }

  /** Describes an action. What is not said of it is not shown. */
  public static final class Builder {
    private static final int MAX_IDS = 1000;

    private final Level level;
    private final String name;
    private final Map<String, Object> shown = new LinkedHashMap<>();
    private String path;
    private List<String> fields = List.of();
    private Function<ActionRow, String> refuse;
    private boolean skips;
    private int maxIds = MAX_IDS;
    private QueryTarget queryTarget;
    private boolean batches;
    private boolean loads;
    private Form form;

    private Builder(Level level, String name, String label) {
      this.level = level;
      this.name = name;
      shown.put("name", name);
      shown.put("label", label);
      shown.put("level", level.name().toLowerCase(java.util.Locale.ROOT));
      runs("custom", name);
    }

    private Builder runs(String processor, String value) {
      shown.put("processor", processor);
      shown.put("value", value);
      return this;
    }

    private Builder show(String key, Object value) {
      shown.put(key, value);
      return this;
    }

    // Where it runs: an event of the client app's own unless said otherwise

    /** It is run here: by a POST to {@code path} below the path of the table. */
    public Builder path(String path) {
      this.path = path;
      return runs("backend", path);
    }

    /** It is run by a POST to another endpoint, given as a path from the root of the server. */
    public Builder post(String url) {
      return runs("backend", url);
    }

    /** It opens a page of the client app; {@code $1} stands for the id of the row. */
    public Builder navigate(String url) {
      return runs("navigate", url);
    }

    // How it looks

    public Builder icon(String icon) {
      return show("icon", icon);
    }

    /** One of {@code positive}, {@code negative}, {@code warning}, {@code primary}, {@code secondary}. */
    public Builder intent(String intent) {
      return show("intent", intent);
    }

    public Builder description(String description) {
      return show("description", description);
    }

    public Builder order(int order) {
      return show("order", order);
    }

    /** The one a click on a row runs; one at most for each level. */
    public Builder asDefault() {
      return show("default", true);
    }

    /** What the client asks before it runs it: {@code $1} stands for the id of the row. */
    public Builder prompt(String text) {
      return show("promptText", text);
    }

    /** {@link #prompt(String)} for one row and for more: {@code $N} stands for how many. */
    public Builder prompt(String one, String more) {
      return show("promptText", List.of(one, more));
    }

    /** A key that runs it. */
    public Builder shortcut(String key) {
      return show("shortcut", key);
    }

    /** What the client asks for in a form, sent as {@code input}. */
    public Builder form(String name, AtNode type) {
      this.form = new Form(name, type, null);
      return show("inputForm", name);
    }

    /** A form another endpoint serves, given as a path from the root of the server. */
    public Builder form(String name, String url) {
      this.form = new Form(name, null, url);
      return show("inputForm", name).show("formUrl", url);
    }

    // What it needs

    /** The fields {@link #refuse} and the handler read of a row, beside those of its id. */
    public Builder fields(String... paths) {
      this.fields = List.of(paths);
      return this;
    }

    /**
     * Tells why a row cannot have the action now: null when it can, an empty text for no reason. It is
     * asked for each row of a list, so it should not read from the database.
     */
    public Builder refuse(Function<ActionRow, String> reason) {
      this.refuse = reason;
      return this;
    }

    /** Rows that are refused are left out; without this one of them refuses the whole request. */
    public Builder skipRefused() {
      this.skips = true;
      return this;
    }

    /** The most ids a request may name: 1000 unless said otherwise. */
    public Builder maxIds(int count) {
      this.maxIds = positive(count);
      return this;
    }

    /** Accepts "all rows that match this query" instead of ids, up to 10,000 rows. */
    public Builder queryTarget() {
      return queryTarget(10_000, 500);
    }

    /** {@code batchSize} is how many rows {@link ActionTarget#batches} gives at a time. */
    public Builder queryTarget(int maxRows, int batchSize) {
      this.queryTarget = new QueryTarget(positive(maxRows), positive(batchSize));
      return this;
    }

    /** The handler takes the rows in batches, from {@link ActionRun#target}. */
    public Builder inBatches() {
      this.batches = true;
      return this;
    }

    /** The handler reads the rows, so each must be there. */
    public Builder withRows() {
      this.loads = true;
      return this;
    }

    private static int positive(int count) {
      if (count < 1) {
        throw new IllegalArgumentException("Expected a positive number, got " + count);
      }
      return count;
    }

    /**
     * @throws IllegalArgumentException when what was said does not go together
     */
    public TableAction build() {
      require(!name.isBlank() && !((String) shown.get("label")).isBlank(), "has no name or label");
      require(level != Level.TABLE || refuse == null && fields.isEmpty(), "is about no row");
      require(level == Level.ROWS || queryTarget == null && !batches && !skips, "is not for rows");
      require(refuse == null || !fields.isEmpty(), "refuses rows without naming the fields it reads");
      require(path != null || queryTarget == null && !batches && !loads, "is not run here");
      require(form == null || !"navigate".equals(shown.get("processor")), "opens a page, not a form");
      TableAction out = new TableAction(this);
      if (queryTarget != null) {
        shown.put("queryTarget", Map.of("maxRows", out.maxRows()));
      }
      return out;
    }

    private void require(boolean met, String problem) {
      if (!met) {
        throw new IllegalArgumentException("Action \"" + name + "\" " + problem);
      }
    }
  }
}
