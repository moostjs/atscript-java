package dev.atscript.workflow.spring;

import dev.atscript.AtType;
import dev.atscript.workflow.FormInput;
import dev.atscript.workflow.Pause;
import dev.atscript.workflow.StepHandler;
import dev.atscript.workflow.StepRun;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.time.Duration;
import java.util.function.Function;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.ResolvableType;
import org.springframework.util.ReflectionUtils;

/** A method with {@link AtStep}, as what a step does. */
final class StepMethod implements StepHandler<Object> {
  private final Object bean;
  private final Method method;

  /** The same one, or that of the proxy around the bean. */
  private final Method called;

  private final Function<StepRun<Object>, Object>[] arguments;
  private final Duration expiresIn;
  private Class<?> context = Object.class;

  @SuppressWarnings({"unchecked", "rawtypes"})
  StepMethod(Object bean, Method method, AtStep step) {
    this.bean = bean;
    this.method = method;
    this.called = AopUtils.selectInvocableMethod(method, bean.getClass());
    if (Modifier.isPrivate(method.getModifiers())) {
      // (one a proxy does not know, as for transactions)
      throw wrong("cannot be private");
    }
    if (Modifier.isFinal(method.getModifiers()) && AopUtils.isAopProxy(bean)) {
      throw wrong("cannot be final: what is around it, as a transaction or a check, would be left out");
    }
    if (method.getReturnType() != void.class && method.getReturnType() != Pause.class) {
      throw wrong("returns something else than nothing or a Pause");
    }
    this.expiresIn =
        step.expiresIn().isEmpty() ? null : DurationStyle.detectAndParse(step.expiresIn());
    Parameter[] parameters = method.getParameters();
    this.arguments = new Function[parameters.length];
    for (int i = 0; i < parameters.length; i++) {
      arguments[i] = argument(parameters[i], ResolvableType.forMethodParameter(method, i));
    }
    ReflectionUtils.makeAccessible(called);
  }

  /** The class of the contexts it works with. */
  @SuppressWarnings("unchecked")
  Class<Object> context() {
    return (Class<Object>) context;
  }

  private IllegalStateException wrong(String what) {
    return new IllegalStateException(
        "The step " + method.getDeclaringClass().getSimpleName() + "." + method.getName() + " " + what);
  }

  private Function<StepRun<Object>, Object> argument(Parameter parameter, ResolvableType type) {
    Class<?> is = parameter.getType();
    if (parameter.isAnnotationPresent(StepInput.class)) {
      if (is == FormInput.class) {
        Class<?> form = form(type.getGeneric(0).resolve(Object.class));
        return run -> run.read(form);
      }
      Class<?> form = form(is);
      if (StepRun.takesData(form)) {
        throw wrong(
            "takes a " + is.getSimpleName() + ", which has actions with data: make it a FormInput<"
                + is.getSimpleName() + ">");
      }
      return run -> run.only(form);
    }
    if (is == StepRun.class) {
      return run -> run;
    }
    if (is.isPrimitive() || context != Object.class) {
      throw wrong(
          "takes a " + is.getSimpleName()
              + ". It can have the context of the workflow, a @StepInput, and a StepRun");
    }
    context = is;
    return StepRun::context;
  }

  private Class<?> form(Class<?> type) {
    if (AtType.of(type) == null) {
      throw wrong("takes a " + type.getSimpleName() + " as input, which is not made from a model");
    }
    return type;
  }

  @Override
  public Pause run(StepRun<Object> step) throws Exception {
    if (expiresIn != null) {
      step.expiresIn(expiresIn);
    }
    Object[] given = new Object[arguments.length];
    for (int i = 0; i < given.length; i++) {
      given[i] = arguments[i].apply(step);
    }
    try {
      return (Pause) called.invoke(bean, given);
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof Exception cause) {
        throw cause;
      }
      if (e.getCause() instanceof Error error) {
        throw error;
      }
      throw e;
    }
  }
}
