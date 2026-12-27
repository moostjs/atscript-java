package dev.atscript.spring;

import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.ActionRules;
import dev.atscript.db.ActionRun;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.Embedding;
import dev.atscript.db.Matching;
import dev.atscript.db.Meanings;
import dev.atscript.db.ReadRules;
import dev.atscript.db.RowIdResolver;
import dev.atscript.db.RowIdUse;
import dev.atscript.db.RowOwner;
import dev.atscript.db.TableActions;
import dev.atscript.db.TableMeta;
import dev.atscript.db.TableReader;
import dev.atscript.db.Translation;
import dev.atscript.db.WriteAction;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.ClassUtils;
import org.springframework.util.DigestUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Lets Atscript clients read a table or a view: {@code /meta} describes it, {@code /query}, {@code
 * /pages} and {@code /one} answer with rows. {@link AtTableController} lets them write too, and
 * methods annotated with {@link AtAction} are what else they may do.
 */
public abstract class AtReadOnlyTableController<T extends AtModel> {
  record Served(byte[] json, String etag) {
    static Served of(byte[] json) {
      return new Served(json, "W/\"" + DigestUtils.md5DigestAsHex(json) + "\"");
    }
  }

  private static final Logger LOG = LoggerFactory.getLogger(AtReadOnlyTableController.class);

  /** What {@link #rowOwner()} returns for the rows of all owners, on purpose. */
  protected static final Object ALL_OWNERS = RowOwner.ALL;

  private final TableReader reader;

  /** The attribute of a request with the owner it was found to be for; null when nobody is asked. */
  private final String owned;

  private final Database database;

  /** The unrestricted answers, by the path the table is served at. */
  private final Map<String, Served> metas = new ConcurrentHashMap<>();

  private final Map<String, Served> forms = new ConcurrentHashMap<>();
  private TablePaths paths;
  private Translating translating = new Translating(null);
  private Embedding embedding;
  private TableGuard guard;
  private boolean readsByPost;
  private OfflineOwner offlineOwner;

  /** Marks the method that describes a table. */
  @Target(ElementType.METHOD)
  @Retention(RetentionPolicy.RUNTIME)
  @interface Meta {}

  // (of this only the class is looked at)
  @SuppressWarnings("this-escape")
  protected AtReadOnlyTableController(AtType<T> type, Database database) {
    AtTable table = AtTable.of(type.node());
    this.owned =
        overrides("rowOwner")
            ? RowOwner.class.getName() + "@" + Integer.toHexString(System.identityHashCode(this))
            : null;
    if (table.owned() && owned == null) {
      throw new IllegalStateException(
          ClassUtils.getUserClass(this).getName() + ": " + RowOwner.needed(table)
              + ". Override rowOwner() to say whose rows a request works on, or return ALL_OWNERS from"
              + " it to serve all of them");
    }
    this.database = owned == null ? database : RowOwner.database(database, this::owner);
    this.reader =
        new TableReader(
            table,
            this.database,
            ControllerActions.of(this),
            this::embedding,
            overrides("computeHost", List.class, Set.class) ? this::computeHost : null,
            overrides("decorateRows", List.class) ? this::decorateRows : null,
            resolver());
  }

  /** (without one nothing is asked, and nothing kept) */
  final RowIdResolver resolver() {
    return overrides("resolveRowIds", List.class, RowIdUse.class) ? this::resolveRowIds : null;
  }

  private boolean overrides(String name, Class<?>... parameters) {
    Method method =
        ReflectionUtils.findMethod(ClassUtils.getUserClass(this), name, parameters);
    return method != null && method.getDeclaringClass() != AtReadOnlyTableController.class;
  }

  /**
   * Puts the values of {@code fields} into the rows of a response. Override it for a view with
   * {@code @db.compute.host} fields: the rows hold what those are computed from.
   */
  protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {}

  /**
   * Adds to the rows of a response what the model does not describe. Override it, and give such keys
   * names that start with {@code $}: {@code row.put("$unread", 3)}. The rows are as the client gets
   * them, with their {@code $actions}; totals and counts have none.
   */
  protected void decorateRows(List<Map<String, Object>> rows) {}

  /**
   * The ids rows have now by those a client sends, one for each and in the same order. Override it
   * where an id can change, as a code that is renamed and still is in links:
   *
   * <pre>{@code
   * @Override
   * protected List<?> resolveRowIds(List<?> ids, RowIdUse use) {
   *   return ids.stream().map(id -> id instanceof String code ? current(code, use) : id).toList();
   * }
   *
   * private String current(String code, RowIdUse use) {
   *   if (tickets.count(use.within(Map.of("code", code))) > 0) {
   *     return code;
   *   }
   *   return renamed.first(Map.of("old", code)).map(Renamed::code).orElse(code);
   * }
   * }</pre>
   *
   * <p>It is asked about {@code /one}, {@code /meta/actions}, the rows to remove and those of an
   * action, each time before a row is read; not about the rows of a body to write. An id is the text
   * of the path, or a map of the fields of a key; for an action always a map. Return an id that names
   * a row, or that you know nothing of, as it is. The same rules hold for the row found, and answers
   * name it by the id the client sent.
   */
  protected List<?> resolveRowIds(List<?> ids, RowIdUse use) {
    return ids;
  }

  /**
   * Whose rows the current request works on. A controller of a table or view with {@code
   * @db.table.ownedBy} has to override it, or the app does not start:
   *
   * <pre>{@code
   * @Override
   * protected Object rowOwner() {
   *   return SignedIn.now().tenantId();
   * }
   * }</pre>
   *
   * <p>All the controller does then is about these rows alone: reads, related rows, writes and actions.
   * A row of somebody else is not found, and new rows get the owner filled in. It is asked once for each
   * request, after its rules; throw an exception to refuse the request. Nothing, an empty text and the
   * like refuse it too.
   *
   * <p>For a table without an owner it is optional, and says whose related rows a request sees: return a
   * map then.
   *
   * @return the value of the field that names the owner, a map by names, which an owner of several
   *     fields needs, or {@link #ALL_OWNERS}
   */
  protected Object rowOwner() {
    // (nobody: whoever calls this one gets no rows, and not those of all)
    return null;
  }

  /**
   * The database for the rows of {@link #rowOwner()}, for the code of the controller itself. Whose they
   * are is found out with each request, so that this can be made once:
   *
   * <pre>{@code
   * InvoiceController(Database database) {
   *   super(Invoice.TYPE, database);
   *   this.invoices = Rows.of(Invoice.TYPE, database());
   * }
   * }</pre>
   *
   * <p>It is the database given to the constructor where {@code rowOwner()} is not overridden.
   */
  protected final Database database() {
    return database;
  }

  /** Whose rows the current request is about, or null when nobody is asked. */
  final RowOwner owner() {
    if (owned == null) {
      return null;
    }
    // (a request made inside of another one may be about somebody else)
    HttpServletRequest request =
        RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes now
            ? now.getRequest()
            : null;
    if (request != null
        && request.getAttribute(owned) instanceof OwnerOf known
        && known.request == request) {
      return known.owner;
    }
    RowOwner owner = RowOwner.of(reader.table(), rowOwner());
    if (request != null) {
      request.setAttribute(owned, new OwnerOf(request, owner));
    }
    return owner;
  }

  private record OwnerOf(HttpServletRequest request, RowOwner owner) {}

  /** What the current request may see. Override it to decide from the signed-in user. */
  protected ReadRules rules() {
    return guard == null ? ReadRules.ALL : guard.reads(guarded(), Endpoint.Now.of(this));
  }

  /** Those for what an endpoint does, also where the application calls it from another one. */
  final ReadRules rules(String endpoint) {
    return Endpoint.Now.doing(this, endpoint, this::rules);
  }

  /** {@link #actionRules()} for a request that all rules have let in: now it is asked whose rows it is about. */
  private ActionRules lastRules() {
    ActionRules rules = actionRules();
    owner();
    return rules;
  }

  /** Which actions the current request may run. Override it to decide from the signed-in user. */
  protected ActionRules actionRules() {
    return guard == null ? ActionRules.ALL : guard.actions(guarded());
  }

  @Autowired(required = false)
  void guard(TableGuard guard) {
    for (String name : List.of("rules", "actionRules", "writeRules")) {
      Method method = ReflectionUtils.findMethod(ClassUtils.getUserClass(this), name);
      if (method != null
          && !method.getDeclaringClass().getPackage().equals(TableGuard.class.getPackage())) {
        throw new IllegalStateException(
            method.getDeclaringClass().getName() + " overrides " + name
                + "(), but a TableGuard decides in this app: have it say so there");
      }
    }
    this.guard = guard;
  }

  final TableGuard guard() {
    return guard;
  }

  final TableGuard.Served guarded() {
    return new TableGuard.Served(
        this, table().type(), table(), tableActions().names(), tableActions().offersOthers());
  }

  /**
   * What makes a vector of a search term, by default the bean there is; null for none. Override it for
   * a table with another model.
   */
  protected Embedding embedding() {
    return embedding;
  }

  @Autowired(required = false)
  void embed(Embedding embedding) {
    this.embedding = embedding;
  }

  @Autowired(required = false)
  void locate(TablePaths paths) {
    this.paths = paths;
  }

  @Autowired(required = false)
  void translate(Translating translating) {
    this.translating = translating;
  }

  @Autowired(required = false)
  void offline(OfflineOwner owner) {
    this.offlineOwner = owner;
  }

  void readsByPost(boolean all) {
    this.readsByPost = all;
  }

  /** A text for the client, in its language. */
  String told(String text) {
    return translating.text(text);
  }

  private String pathOf(String type) {
    return paths == null ? null : paths.of(type);
  }

  /** The controller itself: a proxy has no state of its own. */
  static AtReadOnlyTableController<?> of(Object bean) {
    Object target = AopProxyUtils.getSingletonTarget(bean);
    return (AtReadOnlyTableController<?>) (target == null ? bean : target);
  }

  AtTable table() {
    return reader.table();
  }

  /**
   * The rows a query of a client finds, as the current request sees them: for an endpoint of the
   * application, also one of another controller, that does something with "all rows that match".
   *
   * <pre>{@code
   * @PostMapping("/api/tickets/{id}/attach")
   * void attach(@PathVariable long id, @RequestBody Map<String, Object> query) {
   *   for (var issue : issues.matching(query, Matching.DEFAULT)) {
   *     links.insert(Map.of("ticketId", id, "issueId", issue.get("id")));
   *   }
   * }
   * }</pre>
   *
   * <p>{@link #rules()} are asked; what secures the path of this controller is not, as nothing is
   * requested from it.
   *
   * @param query a query string as for {@code /query}, with filters and {@code $search}; or the object
   *     clients send for it, {@code {q, exclude?, expectCount?, maxRows?}}, as a map or a generated
   *     class
   * @return for each row the fields of its key and what the options select
   * @throws dev.atscript.db.RequestException for a query that is not valid, that finds too many rows,
   *     or other than {@code expectCount}
   */
  public List<Map<String, Object>> matching(Object query, Matching options) {
    Object given = query;
    if (query instanceof AtModel model) {
      Map<String, Object> asked = new LinkedHashMap<>(model.toMap());
      asked.values().removeIf(Objects::isNull);
      given = asked;
    }
    return reader.matching(
        given,
        options,
        Endpoint.Now.as(this, TableGuard.QUERY, this::rules),
        ActionSupport.current());
  }

  /** {@code skips}: whether rows that cannot have the action are left out. */
  ActionRun start(String action, Object body, boolean skips) {
    // (rows that a query finds must be some the request may read)
    boolean found = guard != null && body instanceof Map<?, ?> given && given.containsKey("query");
    ReadRules rules = found ? guard.targets(guarded(), action) : rules();
    return reader.actions().start(action, body, rules, lastRules(), skips);
  }

  TableActions tableActions() {
    return reader.actions();
  }

  @Meta
  @Endpoint(TableGuard.META)
  @GetMapping("/meta")
  public ResponseEntity<byte[]> meta(HttpServletRequest request) {
    String uri = request.getRequestURI();
    String path = uri.substring(0, uri.length() - "/meta".length());
    ReadRules rules = rules(TableGuard.META);
    ActionRules actionRules = lastRules();
    Translation translation = translating.current();
    return served(
        rules == ReadRules.ALL
                && actionRules == ActionRules.ALL
                && !varies(request)
                && !reader.actions().offersOthers()
            ? metas.computeIfAbsent(
                key(filled() ? path + "\nowner" : path, translation),
                key -> describe(path, true, rules, actionRules, translation))
            : describe(path, !varies(request), rules, actionRules, translation),
        offlineOwner);
  }

  /** Whether rows get their owner from the server, whatever the client says. */
  private boolean filled() {
    RowOwner owner = table().owned() ? owner() : null;
    return owner != null && !owner.all();
  }

  /** What an answer is kept by: there is one for each language. */
  static String key(String name, Translation translation) {
    return translation == null ? name : name + "\n" + translation.language();
  }

  /** Whether the path the table is served at has variables. */
  static boolean varies(HttpServletRequest request) {
    return request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String at
        && at.contains("{");
  }

  /** The type of a form an action asks for. */
  @Endpoint("metaForm")
  @GetMapping("/meta/form/{name}")
  public ResponseEntity<byte[]> form(@PathVariable("name") String name) {
    ActionRules rules = lastRules();
    Map<String, Object> type = reader.actions().form(name, rules, this::pathOf);
    Translation translation = translating.current();
    if (guard != null) {
      Map<String, Object> told = guard.form(guarded(), reader.actions().formType(name), type);
      return served(Served.of(json(translation == null ? told : translation.form(told))));
    }
    return served(
        forms.computeIfAbsent(
            key(name, translation),
            key -> Served.of(json(translation == null ? type : translation.form(type)))));
  }

  /** What a row can have now, asked by its id. */
  @Endpoint(TableGuard.ACTIONS)
  @GetMapping("/meta/actions/{id}")
  public ResponseEntity<byte[]> actions(@PathVariable("id") String id) {
    return available(reader.actions().available(id, rules(TableGuard.ACTIONS), lastRules()));
  }

  @Endpoint(TableGuard.ACTIONS)
  @GetMapping("/meta/actions")
  public ResponseEntity<byte[]> actions(HttpServletRequest request) {
    return available(
        reader
            .actions()
            .availableByKey(request.getQueryString(), rules(TableGuard.ACTIONS), lastRules()));
  }

  /**
   * Runs an action of another table, offered by {@link AtActionsFrom}, on the rows of that one which a
   * query of this view names.
   */
  @LateBodies.Whole
  @Endpoint(TableGuard.QUERY)
  @PostMapping("/delegated-actions/{name}")
  public ResponseEntity<byte[]> runOffered(
      @PathVariable("name") String name, HttpServletRequest request, HttpServletResponse response)
      throws Exception {
    EndpointRunner runner = new EndpointRunner(request, response, translating);
    ReadRules rules = rules(TableGuard.QUERY);
    owner();
    Map<String, Object> out =
        reader.actions().runOffered(name, ActionSupport.body(request), rules, runner);
    return out == null
        ? runner.answer()
        : ResponseEntity.status(HttpStatus.CREATED)
            .contentType(MediaType.APPLICATION_JSON)
            .body(json(out));
  }

  private static ResponseEntity<byte[]> available(Object body) {
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .cacheControl(CacheControl.noStore().cachePrivate())
        .body(json(body));
  }

  private static ResponseEntity<byte[]> served(Served meta) {
    return served(meta, null);
  }

  /** {@code owner} names whom the answer is for, or is null. */
  static ResponseEntity<byte[]> served(Served meta, OfflineOwner owner) {
    // (a client asks again each time, and is told when nothing changed)
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .cacheControl(CacheControl.noCache().cachePrivate())
        .varyBy("Authorization", "Cookie")
        .eTag(meta.etag)
        .headers(headers -> Keeping.owner(headers, owner))
        .body(meta.json);
  }

  /** What clients may do to the rows, as {@code /meta} tells them. */
  protected Set<WriteAction> writable() {
    return Set.of();
  }

  /** What there are endpoints for, whoever asks. */
  Set<WriteAction> writes() {
    return Set.of();
  }

  /**
   * What {@code /meta} would tell a client that may see and do everything. (Nothing is asked that may
   * depend on who is signed in.)
   */
  Map<String, Object> facts() {
    return TableMeta.of(
        reader.table(),
        null,
        ReadRules.ALL,
        writes(),
        reader.actions().meta("", ReadRules.ALL, ActionRules.ALL),
        this::pathOf,
        reader.meanings());
  }

  /** {@code fixed}: whether others can refer to the table by its path. */
  private Served describe(
      String path,
      boolean fixed,
      ReadRules rules,
      ActionRules actionRules,
      Translation translation) {
    List<Map<String, Object>> actions = reader.actions().meta(path, rules, actionRules);
    String at = fixed ? path : null;
    Meanings vectors = reader.meanings();
    Map<String, Object> meta =
        guard == null
            ? TableMeta.of(table(), at, rules, writable(), actions, this::pathOf, vectors)
            : TableMeta.whole(table(), at, rules, writable(), actions, this::pathOf, vectors);
    if (filled()) {
      meta = TableMeta.ofOwner(table(), meta);
    }
    if (guard != null) {
      meta = guard.meta(guarded(), meta);
    }
    if (readsByPost) {
      meta = TableMeta.readByPost(meta);
    }
    return Served.of(json(translation == null ? meta : translation.meta(meta)));
  }

  @Endpoint(TableGuard.QUERY)
  @GetMapping("/query")
  public ResponseEntity<byte[]> query(HttpServletRequest request) {
    Keeping keeping = new Keeping(offlineOwner);
    Object answer =
        reader.query(request.getQueryString(), rules(TableGuard.QUERY), lastRules(), keeping);
    return answer instanceof Long count
        ? ResponseEntity.ok()
            .contentType(MediaType.TEXT_PLAIN)
            .headers(keeping::rows)
            .body(json(count))
        : answer(answer, keeping);
  }

  @Endpoint("pages")
  @GetMapping("/pages")
  public ResponseEntity<byte[]> pages(HttpServletRequest request) {
    Keeping keeping = new Keeping(offlineOwner);
    return answer(
        reader.pages(request.getQueryString(), rules("pages"), lastRules(), keeping), keeping);
  }

  /** The rows around a point. Only for tables with an index of places. */
  @Endpoint("geo")
  @GetMapping("/geo")
  public ResponseEntity<byte[]> geo(HttpServletRequest request) {
    Keeping keeping = new Keeping(offlineOwner);
    return answer(
        reader.geo(request.getQueryString(), rules("geo"), lastRules(), keeping), keeping);
  }

  /** {@code GET /query} for a query that is too long for an address: {@code {"q": "…"}}. */
  @Endpoint(TableGuard.QUERY)
  public void queryByPost(HttpServletRequest request, HttpServletResponse response)
      throws Exception {
    ReadsByPost.answer(request, response);
  }

  @Endpoint("pages")
  public void pagesByPost(HttpServletRequest request, HttpServletResponse response)
      throws Exception {
    ReadsByPost.answer(request, response);
  }

  @Endpoint("geo")
  public void geoByPost(HttpServletRequest request, HttpServletResponse response) throws Exception {
    ReadsByPost.answer(request, response);
  }

  @Endpoint(TableGuard.ONE)
  @GetMapping("/one/{id}")
  public ResponseEntity<byte[]> one(@PathVariable("id") String id, HttpServletRequest request) {
    Keeping keeping = new Keeping(offlineOwner);
    return answer(
        reader.one(id, request.getQueryString(), rules(TableGuard.ONE), lastRules(), keeping),
        keeping);
  }

  /** A row that was just inserted, or null when it cannot be shown. */
  Map<String, Object> stored(Object id) {
    try {
      ReadRules rules =
          Endpoint.Now.as(
              this, id instanceof Map ? "getOneComposite" : TableGuard.ONE, this::rules);
      return reader.inserted(id, rules, lastRules());
    } catch (RuntimeException e) {
      if (guard != null && Refusals.is(e)) {
        return null;
      }
      // (the row is stored: this must not look as if it was not)
      LOG.warn("The row {} was inserted, and could not be read back", id, e);
      return null;
    }
  }

  @Endpoint("getOneComposite")
  @GetMapping("/one")
  public ResponseEntity<byte[]> one(HttpServletRequest request) {
    Keeping keeping = new Keeping(offlineOwner);
    return answer(
        reader.one(request.getQueryString(), rules("getOneComposite"), lastRules(), keeping),
        keeping);
  }

  /** An answer without rows a client may keep. */
  static ResponseEntity<byte[]> answer(Object body) {
    return answer(body, new Keeping(null));
  }

  static ResponseEntity<byte[]> answer(Object body, Keeping keeping) {
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .headers(keeping::rows)
        .body(json(body));
  }

  static byte[] json(Object value) {
    return AtJson.write(value).getBytes(StandardCharsets.UTF_8);
  }
}
