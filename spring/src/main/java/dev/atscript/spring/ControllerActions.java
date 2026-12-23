package dev.atscript.spring;

import dev.atscript.AtType;
import dev.atscript.db.ActionRow;
import dev.atscript.db.ActionRun;
import dev.atscript.db.ActionTarget;
import dev.atscript.db.TableAction;
import dev.atscript.db.TableAction.Level;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.MethodMetadata;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

/** Reads the actions of a controller from its annotations. What is wrong with them stops the app. */
final class ControllerActions {
  /** What a parameter of an action is. */
  enum Kind {
    ID(Level.ROW),
    IDS(Level.ROWS),
    ROW(Level.ROW),
    ROWS(Level.ROWS),
    TARGET(Level.ROWS),
    INPUT(null),
    RUN(null);

    final Level level;

    Kind(Level level) {
      this.level = level;
    }

    /** Null for a parameter that is not the action's own. */
    static Kind of(Parameter parameter) {
      Class<?> type = parameter.getType();
      boolean list = type == List.class;
      if (parameter.isAnnotationPresent(ActionInput.class)) {
        return INPUT;
      }
      if (parameter.isAnnotationPresent(ActionId.class)) {
        return list ? IDS : ID;
      }
      if (type == ActionRow.class) {
        return ROW;
      }
      if (type == ActionTarget.class) {
        return TARGET;
      }
      if (type == ActionRun.class) {
        return RUN;
      }
      Class<?> item =
          ResolvableType.forType(parameter.getParameterizedType()).getGeneric(0).resolve();
      return list && item == ActionRow.class ? ROWS : null;
    }
  }

  /** (clients need not know what a variable may be) */
  private static final Pattern VARIABLE =
      Pattern.compile("\\{(\\w+):(?:[^{}]|\\{[^{}]*\\})*\\}");

  private final AtReadOnlyTableController<?> controller;
  private final Map<String, Function<ActionRow, String>> refusals = new HashMap<>();
  private final Set<String> refused = new HashSet<>();

  private ControllerActions(AtReadOnlyTableController<?> controller) {
    this.controller = controller;
  }

  static List<TableAction> of(AtReadOnlyTableController<?> controller) {
    return new ControllerActions(controller).read(ClassUtils.getUserClass(controller));
  }

  private List<TableAction> read(Class<?> type) {
    List<String> written = written(type);
    List<Method> methods =
        Arrays.stream(ReflectionUtils.getUniqueDeclaredMethods(type))
            .sorted(
                Comparator.comparingInt((Method method) -> written.indexOf(method.getName()))
                    .thenComparing(Method::toString))
            .toList();
    for (Method method : methods) {
      AtRefusal refusal = AnnotatedElementUtils.findMergedAnnotation(method, AtRefusal.class);
      if (refusal != null) {
        Function<ActionRow, String> asked = refusal(method);
        for (String name : refusal.value()) {
          require(refusals.put(name, asked) == null, method, "\"" + name + "\" has two refusals");
        }
      }
    }
    List<TableAction> out = new ArrayList<>();
    for (Method method : methods) {
      AtAction action = AnnotatedElementUtils.findMergedAnnotation(method, AtAction.class);
      if (action != null) {
        out.add(action(method, action));
      }
    }
    for (AtClientAction action :
        AnnotatedElementUtils.getMergedRepeatableAnnotations(type, AtClientAction.class)) {
      out.add(elsewhere(action));
    }
    Set<String> unknown = new HashSet<>(refusals.keySet());
    unknown.removeAll(refused);
    if (!unknown.isEmpty()) {
      throw new IllegalStateException(
          type.getName() + " refuses actions it does not have: " + String.join(", ", unknown));
    }
    return out;
  }

  /**
   * The names of the methods in the order they are written, those of the class itself first. (Only
   * its file has that order: the JVM may give them in another one each time.)
   */
  private static List<String> written(Class<?> type) {
    MetadataReaderFactory files = MetadataReaderFactory.create(type.getClassLoader());
    List<String> out = new ArrayList<>();
    for (Class<?> at = type; at != null && at != Object.class; at = at.getSuperclass()) {
      try {
        files.getMetadataReader(at.getName()).getAnnotationMetadata().getDeclaredMethods().stream()
            .map(MethodMetadata::getMethodName)
            .forEach(out::add);
      } catch (IOException e) {
        throw new UncheckedIOException("Cannot read the class file of " + at.getName(), e);
      }
    }
    return out;
  }

  private Function<ActionRow, String> refusal(Method method) {
    require(
        method.getReturnType() == String.class
            && method.getParameterCount() == 1
            && method.getParameterTypes()[0] == ActionRow.class,
        method,
        "a refusal takes an ActionRow and returns a String");
    ReflectionUtils.makeAccessible(method);
    return row -> controller.told((String) ReflectionUtils.invokeMethod(method, controller, row));
  }

  private TableAction action(Method method, AtAction from) {
    Level level = Level.TABLE;
    Set<Kind> kinds = new HashSet<>();
    AtType<?> form = null;
    for (Parameter parameter : method.getParameters()) {
      require(
          !parameter.isAnnotationPresent(RequestBody.class),
          method,
          "an action has no @RequestBody: take what the client sends as @ActionInput");
      Kind kind = Kind.of(parameter);
      if (kind == null) {
        continue;
      }
      require(kinds.add(kind), method, "two parameters are the same part of the request");
      if (kind == Kind.INPUT) {
        form = AtType.of(parameter.getType());
        require(form != null, method, parameter.getType().getName() + " is no generated class");
      } else if (kind.level != null) {
        require(
            level == Level.TABLE || level == kind.level, method, "it is about one row or several");
        level = kind.level;
      }
    }
    require(
        !kinds.contains(Kind.TARGET) || !kinds.contains(Kind.IDS) && !kinds.contains(Kind.ROWS),
        method,
        "it takes the rows in batches or all at once");
    TableAction.Builder out =
        looks(
            TableAction.of(level, from.value(), from.label()),
            new Looks(
                from.icon(), from.intent(), from.description(), from.order(), from.byDefault(),
                from.prompt(), from.shortcut()));
    out.path(path(method)).fields(from.fields()).refuse(refusalOf(from.value()));
    out.maxIds(from.maxIds());
    if (from.skipRefused()) {
      out.skipRefused();
    }
    if (from.queryTarget()) {
      out.queryTarget(from.maxRows(), from.batchSize());
    }
    if (kinds.contains(Kind.TARGET)) {
      out.inBatches();
    }
    if (kinds.contains(Kind.ROW) || kinds.contains(Kind.ROWS)) {
      out.withRows();
    }
    if (form != null) {
      out.form(form.javaType().getSimpleName(), form.node());
    }
    return out.build();
  }

  /** The path of a method below that of its controller. */
  private static String path(Method method) {
    RequestMapping mapping =
        AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
    require(
        mapping != null
            && mapping.path().length == 1
            && Arrays.equals(mapping.method(), new RequestMethod[] {RequestMethod.POST})
            && !mapping.path()[0].contains("*"),
        method,
        "an action needs a @PostMapping with one path");
    require(!Modifier.isPrivate(method.getModifiers()), method, "an action cannot be private");
    String path = mapping.path()[0];
    path = VARIABLE.matcher(path).replaceAll("{$1}");
    return path.startsWith("/") ? path : "/" + path;
  }

  private TableAction elsewhere(AtClientAction from) {
    TableAction.Builder out =
        looks(
            TableAction.of(from.level(), from.value(), from.label()),
            new Looks(
                from.icon(), from.intent(), from.description(), from.order(), from.byDefault(),
                from.prompt(), from.shortcut()));
    if (!from.navigate().isEmpty() && !from.post().isEmpty()) {
      throw new IllegalStateException(
          "Action \"" + from.value() + "\" either opens a page or is run by an endpoint");
    }
    if (!from.navigate().isEmpty()) {
      out.navigate(from.navigate());
    } else if (!from.post().isEmpty()) {
      out.post(from.post());
    }
    if (from.form() != Void.class) {
      AtType<?> form = AtType.of(from.form());
      if (form == null) {
        throw new IllegalStateException(from.form().getName() + " is no generated class");
      }
      out.form(from.form().getSimpleName(), form.node());
    }
    return out.fields(from.fields()).refuse(refusalOf(from.value())).build();
  }

  private Function<ActionRow, String> refusalOf(String name) {
    refused.add(name);
    return refusals.get(name);
  }

  private record Looks(
      String icon,
      String intent,
      String description,
      int order,
      boolean byDefault,
      String[] prompt,
      String shortcut) {}

  private static TableAction.Builder looks(TableAction.Builder out, Looks from) {
    if (!from.icon.isEmpty()) {
      out.icon(from.icon);
    }
    if (!from.intent.isEmpty()) {
      out.intent(from.intent);
    }
    if (!from.description.isEmpty()) {
      out.description(from.description);
    }
    if (from.order != 0) {
      out.order(from.order);
    }
    if (from.byDefault) {
      out.asDefault();
    }
    if (from.prompt.length == 1) {
      out.prompt(from.prompt[0]);
    } else if (from.prompt.length > 1) {
      out.prompt(from.prompt[0], from.prompt[1]);
    }
    if (!from.shortcut.isEmpty()) {
      out.shortcut(from.shortcut);
    }
    return out;
  }

  private static void require(boolean met, Method method, String problem) {
    if (!met) {
      throw new IllegalStateException(
          method.getDeclaringClass().getName() + "." + method.getName() + ": " + problem);
    }
  }
}
