package dev.atscript.arbac.spring;

import dev.atscript.AtModel;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.GovernedTable;
import dev.atscript.arbac.Grant;
import dev.atscript.arbac.Permissions;
import dev.atscript.arbac.Subject;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import java.util.List;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.method.HandlerMethod;

/**
 * What the current request may do, for code of the application:
 *
 * <pre>{@code
 * Grant grant = access.require("reports", "export");
 * List<Order> rows = access.rows(orders, grant).find(Map.of("status", "open"));
 * }</pre>
 *
 * <p>An endpoint that is governed gets the grant for itself as a parameter of type {@link Grant}.
 *
 * @param <A> what is known about a user
 */
public final class CurrentAccess<A> {
  private static final String KEPT = CurrentAccess.class.getName();

  private final Arbac<A> arbac;
  private final CurrentSubject<A> subject;
  private volatile GovernedTable.Registry tables = new GovernedTable.Registry(List.of());

  CurrentAccess(Arbac<A> arbac, CurrentSubject<A> subject) {
    this.arbac = arbac;
    this.subject = subject;
  }

  void serves(List<GovernedTable> all) {
    tables = new GovernedTable.Registry(all);
  }

  /**
   * Who asks.
   *
   * @throws RequestException when nobody is signed in: 401
   */
  public Subject<A> subject() {
    return permissions().subject();
  }

  /** What the request may do of an action, or null for nothing. */
  public Grant grant(String resource, String action) {
    return permissions().grant(resource, action);
  }

  public boolean allows(String resource, String action) {
    return grant(resource, action) != null;
  }

  /**
   * {@link #grant}, refusing the request if there is none.
   *
   * @throws RequestException for that: 403
   */
  public Grant require(String resource, String action) {
    Grant grant = grant(resource, action);
    if (grant == null) {
      throw Permissions.refused(new GovernedTable.Name(resource, action));
    }
    return grant;
  }

  /**
   * {@link #require(String, String)} for a method as roles know it: by its {@link ArbacResource}, or that
   * of its class, and its {@link ArbacAction}. For methods that are called by something else than a
   * request to their path.
   *
   * @return null for a method roles do not decide about, as for an endpoint without these annotations
   */
  public Grant require(HandlerMethod method) {
    GovernedTable.Name name = ArbacGuard.name(method);
    return name == ArbacGuard.OPEN ? null : require(name.resource(), name.action());
  }

  /**
   * Rows as an endpoint may work with them on behalf of the request: those the grant reaches, and what
   * is written has to be in it too, or it is refused.
   *
   * <pre>{@code
   * @PostMapping("/actions/archive")
   * void archive(Grant grant) {
   *   access.rows(orders, grant).updateMany(Map.of("status", "done"), Map.of("archived", true));
   * }
   * }</pre>
   *
   * <p>Which fields are written is up to the endpoint, and so are the values of {@link Grant#set()}.
   */
  public <T extends AtModel> Rows<T> rows(Rows<T> all, Grant grant) {
    return permissions().rows(all, grant);
  }

  /** (the user is looked up once for a request, whatever it is about) */
  Permissions<A> permissions() {
    Permissions<A> out = known();
    if (out == null) {
      throw RequestException.unauthorized("Not authorized", "ARBAC_NOT_AUTHORIZED");
    }
    return out;
  }

  /** The id of the user, or null when nobody is signed in, as where an endpoint is open to all. */
  String userId() {
    Permissions<A> user = known();
    return user == null ? null : user.subject().id();
  }

  /** (null when nobody is signed in) */
  @SuppressWarnings("unchecked")
  private Permissions<A> known() {
    RequestAttributes request = RequestContextHolder.getRequestAttributes();
    Object kept =
        request == null ? null : request.getAttribute(KEPT, RequestAttributes.SCOPE_REQUEST);
    if (kept != null) {
      return (Permissions<A>) kept;
    }
    // (what goes wrong here is an error of the server: to sign in again would not help)
    Subject<A> user = subject.get();
    if (user == null) {
      return null;
    }
    Permissions<A> out = new Permissions<>(arbac, tables, user);
    if (request != null) {
      request.setAttribute(KEPT, out, RequestAttributes.SCOPE_REQUEST);
    }
    return out;
  }

  /**
   * Has the user looked up again by whatever asks next. For work that takes long, as reading a large body as
   * a stream, before its result is kept:
   *
   * <pre>{@code
   * access.refresh();
   * access.require("orders", "import");
   * }</pre>
   */
  public void refresh() {
    RequestAttributes request = RequestContextHolder.getRequestAttributes();
    if (request != null) {
      request.removeAttribute(KEPT, RequestAttributes.SCOPE_REQUEST);
    }
  }
}
