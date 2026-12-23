package dev.atscript.spring;

import dev.atscript.AtNode;
import dev.atscript.db.ActionRules;
import dev.atscript.db.AtTable;
import dev.atscript.db.ReadRules;
import dev.atscript.db.WriteRules;
import java.util.List;
import java.util.Map;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.web.method.HandlerMethod;

/**
 * Decides for all controllers of tables and lists what a request may do, so that none of them has to
 * override {@code rules()} and the like: with a guard they must not. An app has one bean of it at
 * most; the starter for roles, {@code atscript-arbac-spring-boot-starter}, brings one.
 *
 * <p>An endpoint is {@code query}, {@code pages}, {@code geo}, {@code getOne}, {@code
 * getOneComposite}, {@code meta}, {@code metaForm}, {@code metaActions}, {@code insert}, {@code
 * update}, {@code replace}, {@code remove} or {@code removeComposite}; the name of an {@link
 * AtAction}; or that of another method of the controller. Every method may refuse the request by an
 * exception.
 */
public interface TableGuard {
  /** Reads rows: also where they are read for something else. */
  String QUERY = "query";

  String META = "meta";

  /** Reads one row by its id. */
  String ONE = "getOne";

  /** Tells what a row can have now. */
  String ACTIONS = "metaActions";

  /**
   * What is served.
   *
   * @param controller the controller itself, not a proxy of it
   * @param type the model
   * @param table null for a list
   * @param actions the names of its own actions for rows
   * @param offers whether it offers actions of other tables
   */
  record Served(
      Object controller, AtNode type, AtTable table, List<String> actions, boolean offers) {}

  /** Tells once what there is, before the first request. */
  void serves(List<Served> all);

  ReadRules reads(Served served, String endpoint);

  /** The rules for a query that names the rows to run an action on. */
  default ReadRules targets(Served served, String action) {
    return reads(served, QUERY);
  }

  WriteRules writes(Served served, String endpoint);

  ActionRules actions(Served served);

  /**
   * What {@code /meta} tells the request.
   *
   * @param all what it tells one who may do everything, but for the actions and what can be searched
   */
  Map<String, Object> meta(Served served, Map<String, Object> all);

  /** The type of a form, without what the request may not see. It is not to be changed. */
  Map<String, Object> form(Served served, AtNode type, Map<String, Object> told);

  /** The name of the endpoint a method of a controller of tables or lists is. */
  static String endpoint(HandlerMethod method) {
    return Endpoint.Now.name(method);
  }

  /** The controller of an endpoint itself, where Spring has the name of its bean or a proxy. */
  static Object controller(HandlerMethod method) {
    Object bean = method.createWithResolvedBean().getBean();
    Object target = AopProxyUtils.getSingletonTarget(bean);
    return target == null ? bean : target;
  }
}
