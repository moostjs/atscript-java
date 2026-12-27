package dev.atscript.spring;

import static dev.atscript.spring.AtReadOnlyTableController.json;
import static dev.atscript.spring.AtReadOnlyTableController.key;
import static dev.atscript.spring.AtReadOnlyTableController.served;
import static dev.atscript.spring.AtReadOnlyTableController.varies;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.ListReader;
import dev.atscript.db.ReadRules;
import dev.atscript.db.TableMeta;
import dev.atscript.db.Translation;
import dev.atscript.spring.AtReadOnlyTableController.Meta;
import dev.atscript.spring.AtReadOnlyTableController.Served;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Lets Atscript clients choose from a fixed list that is in no database: the values of a field that
 * refers to the model of the list ({@code status: Status.id}). Extend it, and give the class its
 * path:
 *
 * <pre>{@code
 * @RestController
 * @RequestMapping("/api/statuses")
 * class StatusController extends AtListController<Status> {
 *   StatusController() {
 *     super(Status.TYPE, List.of(new Status("open", "Open"), new Status("done", "Done")));
 *   }
 * }
 * }</pre>
 *
 * <p>{@code @ui.dict.*} annotations of the model tell clients what to offer; they restrict nothing.
 */
public abstract class AtListController<T extends AtModel> {
  private final ListReader reader;

  /** The unrestricted answers, by the path the list is served at. */
  private final Map<String, Served> metas = new ConcurrentHashMap<>();

  private TablePaths paths;
  private TableGuard guard;
  private boolean readsByPost;
  private OfflineOwner offlineOwner;
  private Translating translating = new Translating(null);

  protected AtListController(AtType<T> type, List<T> rows) {
    this.reader = new ListReader(type.node(), rows);
  }

  /** What the current request may see. Override it to decide from the signed-in user. */
  protected ReadRules rules() {
    return guard == null ? ReadRules.ALL : guard.reads(guarded(), Endpoint.Now.of(this));
  }

  /** Those for what an endpoint does, also where the application calls it from another one. */
  private ReadRules rules(String endpoint) {
    return Endpoint.Now.doing(this, endpoint, this::rules);
  }

  @Autowired(required = false)
  void guard(TableGuard guard) {
    Method method = ReflectionUtils.findMethod(ClassUtils.getUserClass(this), "rules");
    if (method != null && method.getDeclaringClass() != AtListController.class) {
      throw new IllegalStateException(
          method.getDeclaringClass().getName()
              + " overrides rules(), but a TableGuard decides in this app: have it say so there");
    }
    this.guard = guard;
  }

  private TableGuard.Served guarded() {
    return new TableGuard.Served(this, reader.type(), null, List.of(), false);
  }

  /** What a bean serves as a list, or null for one that does not. */
  static TableGuard.Served guarded(Object bean) {
    Object target = AopProxyUtils.getSingletonTarget(bean);
    return (target == null ? bean : target) instanceof AtListController<?> list
        ? list.guarded()
        : null;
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

  /** The rows of a list, or null for a bean that serves none. */
  static ListReader of(Object bean) {
    Object target = AopProxyUtils.getSingletonTarget(bean);
    return (target == null ? bean : target) instanceof AtListController<?> list
        ? list.reader
        : null;
  }

  /** The id of the model of a list, or null for a bean that serves none. */
  static String typeOf(Object bean) {
    ListReader list = of(bean);
    return list == null ? null : list.type().id();
  }

  @Meta
  @Endpoint(TableGuard.META)
  @GetMapping("/meta")
  public ResponseEntity<byte[]> meta(HttpServletRequest request) {
    String uri = request.getRequestURI();
    String path = uri.substring(0, uri.length() - "/meta".length());
    ReadRules rules = rules(TableGuard.META);
    Translation translation = translating.current();
    return served(
        rules == ReadRules.ALL && !varies(request)
            ? metas.computeIfAbsent(
                key(path, translation), key -> describe(path, rules, translation))
            : describe(varies(request) ? null : path, rules, translation),
        offlineOwner);
  }

  private Served describe(String path, ReadRules rules, Translation translation) {
    Map<String, Object> meta =
        reader.meta(path, rules, type -> paths == null ? null : paths.of(type));
    if (guard != null) {
      meta = guard.meta(guarded(), meta);
    }
    if (readsByPost) {
      meta = TableMeta.readByPost(meta);
    }
    return Served.of(json(translation == null ? meta : translation.meta(meta)));
  }

  private ResponseEntity<byte[]> answer(Object rows) {
    Keeping keeping = new Keeping(offlineOwner);
    keeping.accept(reader.offline());
    return AtReadOnlyTableController.answer(rows, keeping);
  }

  @Endpoint(TableGuard.QUERY)
  @GetMapping("/query")
  public ResponseEntity<byte[]> query(HttpServletRequest request) {
    return answer(reader.query(request.getQueryString(), rules(TableGuard.QUERY)));
  }

  @Endpoint("pages")
  @GetMapping("/pages")
  public ResponseEntity<byte[]> pages(HttpServletRequest request) {
    return answer(reader.pages(request.getQueryString(), rules("pages")));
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

  @Endpoint(TableGuard.ONE)
  @GetMapping("/one/{id}")
  public ResponseEntity<byte[]> one(@PathVariable("id") String id) {
    return answer(reader.one(id, rules(TableGuard.ONE)));
  }

  @Endpoint("getOneComposite")
  @GetMapping("/one")
  public ResponseEntity<byte[]> one(HttpServletRequest request) {
    return answer(reader.one(request::getParameter, rules("getOneComposite")));
  }
}
