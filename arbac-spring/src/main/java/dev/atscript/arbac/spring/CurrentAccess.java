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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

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
  private static final Logger LOG = LoggerFactory.getLogger(CurrentAccess.class);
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
  @SuppressWarnings("unchecked")
  Permissions<A> permissions() {
    RequestAttributes request = RequestContextHolder.getRequestAttributes();
    Object kept =
        request == null ? null : request.getAttribute(KEPT, RequestAttributes.SCOPE_REQUEST);
    if (kept != null) {
      return (Permissions<A>) kept;
    }
    Permissions<A> out = new Permissions<>(arbac, tables, asked());
    if (request != null) {
      request.setAttribute(KEPT, out, RequestAttributes.SCOPE_REQUEST);
    }
    return out;
  }

  private Subject<A> asked() {
    Subject<A> out;
    try {
      out = subject.get();
    } catch (RequestException e) {
      throw e;
    } catch (RuntimeException e) {
      // (what went wrong is nothing to tell someone who may not even be signed in)
      LOG.warn("It could not be found out who a request is from", e);
      throw unknown();
    }
    if (out == null) {
      throw unknown();
    }
    return out;
  }

  private static RequestException unknown() {
    return RequestException.unauthorized("Not authorized", "ARBAC_NOT_AUTHORIZED");
  }
}
