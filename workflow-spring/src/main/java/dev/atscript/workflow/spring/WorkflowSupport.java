package dev.atscript.workflow.spring;

import dev.atscript.db.Translation;
import dev.atscript.spring.Translating;
import dev.atscript.workflow.ContextMapper;
import dev.atscript.workflow.Flow;
import dev.atscript.workflow.Outlet;
import dev.atscript.workflow.StateStrategy;
import dev.atscript.workflow.WorkflowTexts;
import dev.atscript.workflow.WorkflowTrigger;
import dev.atscript.workflow.Workflows;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ReflectionUtils;

/** What the workflow controllers of an app have in common: its workflows, and what keeps their states. */
public final class WorkflowSupport {
  static final String SEALED = "sealed";

  private final ListableBeanFactory beans;
  private final ContextMapper contexts;
  private final Map<String, StateStrategy> strategies;
  private final List<Outlet> outlets;
  private final Translating translating;
  private final Map<Translation, WorkflowTexts> texts = new ConcurrentHashMap<>();
  private Workflows workflows;

  WorkflowSupport(
      ListableBeanFactory beans,
      ContextMapper contexts,
      Map<String, StateStrategy> strategies,
      List<Outlet> outlets,
      Translating translating) {
    this.beans = beans;
    this.contexts = contexts;
    this.strategies = strategies;
    this.outlets = outlets;
    this.translating = translating;
  }

  private static String under(String prefix, String name) {
    return prefix.isEmpty() || name.startsWith("/") ? name : prefix + "/" + name;
  }

  /** (once all beans are there: workflows use some) */
  private synchronized Workflows workflows() {
    if (workflows == null) {
      Workflows.Builder out = Workflows.builder().contexts(contexts);
      beans.getBeansWithAnnotation(AtWorkflows.class).values().forEach(bean -> add(out, bean));
      beans.getBeansOfType(WorkflowSource.class).values().forEach(bean -> bean.addTo(out));
      workflows = out.build();
    }
    return workflows;
  }

  private static void add(Workflows.Builder out, Object bean) {
    Class<?> type = AopUtils.getTargetClass(bean);
    String prefix = AnnotatedElementUtils.findMergedAnnotation(type, AtWorkflows.class).value();
    MethodIntrospector.selectMethods(
            type,
            (Method method) -> AnnotatedElementUtils.findMergedAnnotation(method, AtFlow.class))
        .forEach(
            (method, flow) -> {
              if (method.getParameterCount() > 0 || method.getReturnType() != Flow.class) {
                throw new IllegalStateException(
                    "The workflow " + type.getSimpleName() + "." + method.getName()
                        + " must take nothing and return a Flow");
              }
              Method own = AopUtils.selectInvocableMethod(method, bean.getClass());
              ReflectionUtils.makeAccessible(own);
              out.flow(prefix, flow.value(), (Flow<?>) ReflectionUtils.invokeMethod(own, bean));
            });
    MethodIntrospector.selectMethods(
            type,
            (Method method) -> AnnotatedElementUtils.findMergedAnnotation(method, AtStep.class))
        .forEach(
            (method, step) -> {
              StepMethod does = new StepMethod(bean, method, step);
              out.step(under(prefix, step.value()), does.context(), does);
            });
  }

  /**
   * An endpoint for some of the workflows. To be asked for when all beans are there, as in {@link
   * org.springframework.beans.factory.SmartInitializingSingleton}.
   *
   * @param settings changes what it does
   * @param flows the ids of the workflows; there must be one
   */
  public WorkflowEndpoint endpoint(Consumer<WorkflowTrigger.Builder> settings, String... flows) {
    if (flows.length == 0) {
      throw new IllegalArgumentException("An endpoint needs workflows");
    }
    WorkflowTrigger.Builder out = trigger().allow(flows);
    settings.accept(out);
    return new WorkflowEndpoint(out.build());
  }

  /**
   * The name of what keeps states whose tokens are good once: for {@link
   * dev.atscript.workflow.StepRun#keepIn}, when something is at stake.
   *
   * @throws IllegalStateException when there is none, or several
   */
  public String once() {
    List<String> out =
        strategies.entrySet().stream()
            .filter(one -> one.getValue().once())
            .map(Map.Entry::getKey)
            .toList();
    if (out.size() != 1) {
      throw new IllegalStateException(
          out.isEmpty()
              ? "There is no place for states that are used once: declare a bean of type"
                  + " dev.atscript.workflow.HeldStates"
              : "There are several places for states that are used once, and one is needed: " + out);
    }
    return out.get(0);
  }

  private WorkflowTrigger.Builder trigger() {
    if (strategies.isEmpty()) {
      throw new IllegalStateException(
          "Nothing keeps the states of workflows that wait: set atscript.workflow.secret to what"
              + " `openssl rand -hex 32` gives, or declare a bean of type"
              + " dev.atscript.workflow.StateStrategy");
    }
    WorkflowTrigger.Builder out = WorkflowTrigger.of(workflows()).texts(this::texts);
    strategies.forEach(out::states);
    if (strategies.containsKey(SEALED)) {
      out.startIn(flow -> SEALED);
    }
    outlets.forEach(out::outlet);
    return out;
  }

  private WorkflowTexts texts() {
    Translation now = translating.current();
    return now == null
        ? WorkflowTexts.PLAIN
        : texts.computeIfAbsent(now, WorkflowTexts::of);
  }
}
