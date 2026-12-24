package dev.atscript.workflow;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtNode;
import dev.atscript.AtType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** The workflows of conformance/workflows.ts: they are data, and their steps do what it says. */
final class Recorded {
  static final Path DIR =
      Path.of(System.getProperty("workflows.dir", "../conformance/golden/workflows"));
  static final AtGraph GRAPH = AtGraph.parse(read("graph.json"));

  /** What a step fails with. */
  static final class Failure extends RuntimeException {
    final int status;

    Failure(int status, String message) {
      super(message);
      this.status = status;
    }
  }

  private Recorded() {}

  static String read(String name) {
    try {
      return Files.readString(DIR.resolve(name));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  static AtType<Map<String, Object>> form(String name) {
    AtNode node = GRAPH.type("forms.as", name);
    return new AtType<>((Class) Map.class, node, Recorded::map);
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  private static final Class<Map<String, Object>> CONTEXT = (Class) Map.class;

  static Workflows workflows(Map<String, Object> data) {
    Workflows.Builder out = Workflows.builder();
    map(data.get("flows"))
        .forEach(
            (id, value) -> {
              Map<String, Object> flow = map(value);
              String prefix = (String) flow.get("prefix");
              Flow<Map<String, Object>> steps = Flow.of(CONTEXT);
              add(steps, (List<?>) flow.get("schema"));
              out.flow(prefix, prefix.isEmpty() ? id : id.substring(prefix.length() + 1), steps);
            });
    map(data.get("steps"))
        .forEach((id, ops) -> out.step(id, CONTEXT, step -> run(step, (List<?>) ops)));
    return out.build();
  }

  private static void add(Flow<Map<String, Object>> flow, List<?> items) {
    for (Object one : items) {
      if (one instanceof String step) {
        flow.step(step);
        continue;
      }
      Map<String, Object> item = map(one);
      Predicate<Map<String, Object>> condition = condition(item.get("condition"));
      if (item.get("break") != null) {
        flow.breakIf(condition(item.get("break")));
      } else if (item.get("continue") != null) {
        flow.continueIf(condition(item.get("continue")));
      } else if (item.get("while") != null) {
        flow.loop(
            condition(item.get("while")),
            ((Number) item.get("maxRounds")).intValue(),
            inner -> add(inner, (List<?>) item.get("steps")));
      } else if (item.get("steps") != null) {
        flow.when(condition, inner -> add(inner, (List<?>) item.get("steps")));
      } else {
        flow.step((String) item.get("id"), condition);
      }
    }
  }

  private static boolean truthy(Object value) {
    return value != null
        && !value.equals("")
        && !value.equals(false)
        && !(value instanceof Number number && number.doubleValue() == 0);
  }

  private static int number(Object value) {
    return value == null ? 0 : ((Number) value).intValue();
  }

  private static Predicate<Map<String, Object>> condition(Object given) {
    if (given == null) {
      return null;
    }
    List<?> is = (List<?>) given;
    return switch ((String) is.get(0)) {
      case "below" -> context -> number(context.get(is.get(1))) < number(is.get(2));
      case "has" -> context -> truthy(context.get(is.get(1)));
      case "not" -> context -> !truthy(context.get(is.get(1)));
      case "yes" -> context -> true;
      default -> context -> false;
    };
  }

  private static Pause run(StepRun<Map<String, Object>> step, List<?> ops) {
    Map<String, Object> context = step.context();
    // (what a parameter reads, it reads before the step begins)
    Object given = null;
    for (Object one : ops) {
      List<?> op = (List<?>) one;
      if (op.get(0).equals("read")) {
        given = step.read(form((String) op.get(1))).values();
      } else if (op.get(0).equals("only")) {
        given = step.only(form((String) op.get(1)));
      }
    }
    for (Object one : ops) {
      List<?> op = (List<?>) one;
      Object a = op.get(1 < op.size() ? 1 : 0);
      Object b = op.size() > 2 ? op.get(2) : null;
      switch ((String) op.get(0)) {
        case "set" -> context.put((String) a, b);
        case "add" -> context.put((String) a, number(context.get(a)) + 1);
        case "swap" -> step.keepIn((String) a);
        case "renew" -> step.renewToken();
        case "ask" -> context.put((String) a, step.input(form((String) a)));
        case "read", "only" -> context.put((String) a, given);
        case "action" -> context.put("action", step.action(form((String) a)));
        case "wrong" -> {
          if (!truthy(context.get("warned"))) {
            context.put("warned", true);
            Pause pause = step.ask(form((String) a));
            if (b != null) {
              map(b).forEach((path, text) -> pause.error(path, (String) text));
            }
            if (op.get(3) != null) {
              pause.error((String) op.get(3));
            }
            throw pause;
          }
        }
        case "fail" -> {
          if (!truthy(context.get("failed")) || number(context.get("n")) % 2 != 0) {
            throw new Failure(number(a), (String) b);
          }
        }
        case "finish" -> step.finish(finish(Finish.with(map(a).get("data")), map(a)));
        case "abort" ->
            step.finish(finish(Finish.aborted((String) a), b == null ? Map.of() : map(b)));
        default -> {
          if (!truthy(context.get("mailed"))) {
            context.put("mailed", true);
            if (op.get(0).equals("mail")) {
              Map<String, Object> values = new LinkedHashMap<>();
              values.put("n", context.get("n"));
              return Pause.email((String) a, (String) b, values);
            }
            return op.get(0).equals("tell")
                ? Pause.outlet("http", a, null, null, b == null ? null : map(b))
                : Pause.outlet((String) a, null, "x", null, null);
          }
          context.put("mailed", false);
        }
      }
    }
    return null;
  }

  private static Finish finish(Finish out, Map<String, Object> told) {
    if (told.get("message") != null) {
      Map<String, Object> message = map(told.get("message"));
      out.message(
          Finish.Level.valueOf(((String) message.get("level")).toUpperCase(java.util.Locale.ROOT)),
          (String) message.get("text"));
    }
    if (told.get("next") != null) {
      Map<String, Object> next = map(told.get("next"));
      switch ((String) next.get("trigger")) {
        case "immediate" -> out.go(go(next));
        case "auto" -> {
          Duration time = Duration.ofMillis(number(next.get("timeoutMs")));
          Map<String, Object> skip = map(next.get("skipButton"));
          if ("cancel".equals(skip.get("behavior"))) {
            out.goAfterUnless(time, go(next), (String) skip.get("label"));
          } else {
            out.goAfter(time, go(next), (String) skip.get("label"));
          }
        }
        default -> {
          List<Finish.Choice> others = new ArrayList<>();
          ((List<?>) next.get("options")).forEach(one -> others.add(choice(one)));
          out.choose(
              next.get("primary") == null ? null : choice(next.get("primary")),
              others.toArray(new Finish.Choice[0]));
        }
      }
    }
    return out;
  }

  private static Finish.Choice choice(Object button) {
    return new Finish.Choice((String) map(button).get("label"), go(map(button)));
  }

  private static Go go(Map<String, Object> of) {
    Map<String, Object> action = map(of.get("action"));
    return switch ((String) action.get("type")) {
      case "redirect" -> Go.to((String) action.get("target"), (String) action.get("reason"));
      case "reload" -> Go.reload();
      default -> Go.dismiss();
    };
  }

  static String json(Object value) {
    return AtJson.write(value);
  }
}
