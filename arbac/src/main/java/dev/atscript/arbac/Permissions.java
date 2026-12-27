package dev.atscript.arbac;

import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.db.ActionRules;
import dev.atscript.db.AtTable;
import dev.atscript.db.ReadRules;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.WriteRules;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * What one request may do. The roles are asked once for each question. For the thread of the request
 * only.
 */
public final class Permissions<A> {
  private static final System.Logger LOG = System.getLogger(Permissions.class.getName());

  private record Question(GovernedTable table, String action) {}

  private final Arbac<A> arbac;
  private final GovernedTable.Registry tables;
  private final Subject<A> subject;
  private final Map<Question, Grant> grants = new HashMap<>();
  private final Map<String, Grant> readable = new HashMap<>();

  public Permissions(Arbac<A> arbac, GovernedTable.Registry tables, Subject<A> subject) {
    this.arbac = arbac;
    this.tables = tables;
    this.subject = subject;
  }

  public Subject<A> subject() {
    return subject;
  }

  /** What the request may do of an action that is about no table, or null for nothing. */
  public Grant grant(String resource, String action) {
    return arbac.evaluate(resource, action, subject);
  }

  /** What the request may do of an action of a table, or null for nothing. */
  public Grant grant(GovernedTable table, String action) {
    Question question = new Question(table, action);
    if (!grants.containsKey(question)) {
      GovernedTable.Name name = table.name(action);
      grants.put(
          question,
          arbac.evaluate(
              name.resource(),
              name.action(),
              subject,
              table::fieldsIn,
              grant -> checkFields(grant, table.table(), name)));
    }
    return grants.get(question);
  }

  /** (a fixed list has no relations) */
  private void checkFields(Grant grant, AtTable table, GovernedTable.Name name) {
    if (table != null) {
      grant.scopes().forEach(scope -> checkFields(scope, table, name));
    }
  }

  /**
   * Looks at the fields a scope names. One that is hidden below a relation would not be: its rows follow
   * {@link Scope#related}, or what the role may read of the other table. A name the table does not have is
   * only told of, as a rule may be for several tables.
   */
  private void checkFields(Scope scope, AtTable table, GovernedTable.Name name) {
    for (String path : scope.projection.paths) {
      AtTable.Relation relation = table.relation(path);
      if (scope.projection.mode == Projection.Mode.EXCEPT
          && relation != null
          && !relation.name().equals(path)) {
        throw new IllegalStateException(
            "A role hides \"" + path + "\" for \"" + name.action() + "\" on \"" + name.resource()
                + "\", but \"" + relation.name() + "\" is a relation, and its rows would still have it. Write "
                + ".related(\"" + relation.name() + "\", Scope.ALL.without(\""
                + path.substring(relation.name().length() + 1)
                + "\")), or hide it where the role reads the other table");
      }
      if (!table.exists(path)) {
        warn(
            "A role names the field \"{0}\", which {1} does not have: it neither shows nor hides anything",
            path,
            table);
      } else if (relation != null && !relation.name().equals(path)) {
        warn(
            "A role shows \"{0}\" of {1} only, but the rows of a relation come with all the role may read of"
                + " them: limit them with .related(…, Scope.ALL.only(…))",
            path,
            table);
      }
    }
    scope.related.forEach(
        (relation, inside) -> {
          AtTable.Relation found = table.relation(relation);
          if (found != null && found.name().equals(relation)) {
            checkFields(inside, table.related(found), name);
          } else {
            warn(
                "A role limits the relation \"{0}\", which {1} does not have: it limits nothing. For one further"
                    + " on, put .related(…) inside that of the relation before it",
                relation,
                table);
          }
        });
  }

  /** Once for each field: rules are asked with every request. */
  private void warn(String message, String path, AtTable table) {
    tables.known(
        message + " " + table.type().id() + " " + path,
        () -> {
          LOG.log(System.Logger.Level.WARNING, message, path, table.type().id());
          return true;
        });
  }

  /** {@link #grant(GovernedTable, String)}, refusing the request if there is none. */
  public Grant require(GovernedTable table, String action) {
    Grant grant = grant(table, action);
    if (grant == null) {
      throw refused(table.name(action));
    }
    return grant;
  }

  /** The answer to a request nothing allows. */
  public static RequestException refused(GovernedTable.Name name) {
    return RequestException.forbidden(
        "Insufficient privileges for action \"" + name.action() + "\" on resource \""
            + name.resource() + "\"",
        "ARBAC_INSUFFICIENT_PRIVILEGES",
        Map.of("action", name.action(), "resource", name.resource()));
  }

  /** What the request may see while it does an action, refusing it if nothing allows that. */
  public ReadRules reads(GovernedTable table, String action) {
    Grant grant = require(table, action);
    return table.table() == null
        ? new GrantedList(table.type(), grant)
        : new GrantedReads(table.table(), grant, this, GovernedTable.WRITES.contains(action));
  }

  /** The rows a query of the request may find to run an action on: it must be allowed to read them. */
  public ReadRules targets(GovernedTable table, String action) {
    Map<String, Object> filter = require(table, action).filter();
    return new GrantedReads(table.table(), require(table, "query"), this).within(filter);
  }

  /**
   * What the request may see while it asks what a row can have now: which rows an action is for says
   * {@link #actions}. It is refused if none of these actions is allowed.
   *
   * @param offers whether there are actions of other tables too, which have rules of their own
   */
  public ReadRules offers(GovernedTable table, List<String> actions, boolean offers) {
    List<Grant> all =
        actions.stream().map(name -> grant(table, name)).filter(Objects::nonNull).toList();
    if (!all.isEmpty()) {
      return new GrantedReads(table.table(), Grant.either(all).ofAllRows(), this);
    }
    if (!offers) {
      throw refused(table.name("metaActions"));
    }
    return new GrantedReads(
        table.table(), new Grant(List.of(Scope.where(Conditions.NOTHING))), this);
  }

  /** What the request may write by an action, refusing it if nothing allows that. */
  public WriteRules writes(GovernedTable table, String action) {
    if (GovernedTable.READS.contains(action)) {
      throw new IllegalArgumentException("\"" + action + "\" writes nothing");
    }
    return new GrantedWrites(table.table(), require(table, action), this, () -> shown(table));
  }

  /**
   * Rows as an endpoint of the application may work with them on behalf of the request: those the grant
   * reaches, and what is written has to be in it too, with what it refers to. Of related rows those are
   * loaded that the request may read. Which fields are read and written is up to the application, and
   * so are the values of {@link Grant#set()}.
   */
  public <T extends AtModel> Rows<T> rows(Rows<T> all, Grant grant) {
    checkFields(grant, all.table(), new GovernedTable.Name(all.table().type().id(), "rows"));
    return all.within(
        grant.filter(),
        new GrantedWrites(all.table(), grant, this, null),
        new GrantedReads(all.table(), grant, this));
  }

  /** What the request may read of a table where it is served, in any way; null for nothing. */
  private ReadRules shown(GovernedTable table) {
    List<Grant> all =
        Stream.of("query", "pages", "getOne", "getOneComposite")
            .map(name -> grant(table, name))
            .filter(Objects::nonNull)
            .toList();
    return all.isEmpty() ? null : new GrantedReads(table.table(), Grant.either(all), this);
  }

  /** Which actions the request may run. */
  public ActionRules actions(GovernedTable table) {
    Map<String, ReadRules> seen = new HashMap<>();
    return new ActionRules() {
      @Override
      public boolean allows(String action) {
        return grant(table, action) != null;
      }

      @Override
      public Map<String, Object> scope(String action) {
        Grant grant = grant(table, action);
        return grant == null ? Conditions.NOTHING : grant.filter();
      }

      @Override
      public boolean visible(String action, String path) {
        Grant grant = grant(table, action);
        return grant != null
            && table
                .table()
                .visible(
                    path,
                    seen.computeIfAbsent(
                        action,
                        name -> new GrantedReads(table.table(), grant, Permissions.this)));
      }
    };
  }

  /**
   * What {@code /meta} tells the request of a table.
   *
   * @param all what it would tell one who may do everything: {@link
   *     dev.atscript.db.TableMeta#whole}
   */
  public Map<String, Object> meta(GovernedTable table, Map<String, Object> all) {
    return new GrantedMeta(table, this).of(all);
  }

  /**
   * The type of a form, without what refers to rows the request may not see.
   *
   * @param told the type as clients get it
   */
  public Map<String, Object> form(AtNode type, Map<String, Object> told) {
    return new GrantedMeta(type, this).form(told);
  }

  <T> T known(String name, Supplier<T> find) {
    return tables.known(name, find);
  }

  boolean rows(String type, AtNode from) {
    return tables.rows(type, from);
  }

  /** Which fields the request may see of the rows of a model, or null for none of them. */
  Predicate<String> seen(String type) {
    for (GovernedTable one : tables.serving(type)) {
      if (one.table() == null) {
        Grant grant = grant(one, "query");
        if (grant != null) {
          return new GrantedList(one.type(), grant)::visible;
        }
        continue;
      }
      AtTable table = one.type().id().equals(type) ? one.table() : one.table().entry();
      Grant grant = readable(table);
      if (grant == null) {
        return null;
      }
      GrantedReads reads = new GrantedReads(table, grant, this);
      return field -> table.visible(field, reads);
    }
    return null;
  }

  /** What the request may read of a table by itself, wherever that is served; null for nothing. */
  Grant readable(AtTable table) {
    String type = table.type().id();
    if (!readable.containsKey(type)) {
      List<Grant> all = new ArrayList<>();
      for (GovernedTable one : tables.serving(type)) {
        Grant grant = grant(one, "query");
        if (grant != null && !one.type().id().equals(type)) {
          grant = grant.without(one.table().own(), identifiers(table));
        }
        if (grant != null) {
          all.add(grant);
        }
      }
      readable.put(type, all.isEmpty() ? null : Grant.either(all));
    }
    return readable.get(type);
  }

  /** The fields that say which row it is: they are never hidden. */
  static Set<String> identifiers(AtTable table) {
    Set<String> out = new LinkedHashSet<>(table.primaryKey());
    out.addAll(table.preferredId());
    return out;
  }
}
