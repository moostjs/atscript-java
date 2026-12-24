package dev.atscript.workflow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Tells someone that a workflow waits for them, and how to go on with it. */
public interface Outlet {
  String EMAIL = "email";

  /** The name steps know it by: that of {@link Pause#outlet}. */
  String name();

  /**
   * Whether the token goes to someone else than who asks, as in an email. Then it is not in the answer,
   * and the client that asked cannot go on: its token, if it had one, is used up, unless its state was
   * sealed.
   */
  boolean elsewhere();

  /**
   * Tells it.
   *
   * @return what the client gets, or null for nothing in particular
   */
  Object tell(Pause pause, String token);

  /** What is sent for a workflow that waits. */
  record Mail(String target, String template, Map<String, Object> context, String token) {
    /** (without the token: who reads a log could use it) */
    @Override
    public String toString() {
      return "Mail[template=" + template + "]";
    }
  }

  /**
   * Sends emails: the app makes the text, with a link to its page that has the token in it, as {@code
   * https://shop.example/invite?wfs=<token>}.
   */
  static Outlet email(Consumer<Mail> sender) {
    return new Outlet() {
      @Override
      public String name() {
        return EMAIL;
      }

      @Override
      public boolean elsewhere() {
        return true;
      }

      @Override
      public Object tell(Pause pause, String token) {
        Map<String, Object> context = pause.context() == null ? Map.of() : pause.context();
        sender.accept(
            new Mail(
                pause.target() == null ? "" : pause.target(),
                pause.template() == null ? "" : pause.template(),
                context,
                token));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sent", true);
        out.put("outlet", EMAIL);
        return out;
      }
    };
  }

  /** The answer to the request itself. Every trigger has it. */
  Outlet HTTP =
      new Outlet() {
        private static final List<String> SIGNALS = List.of("finished", "sent", "outlet", "error");

        @Override
        public String name() {
          return Pause.HTTP;
        }

        @Override
        public boolean elsewhere() {
          return false;
        }

        @Override
        public Object tell(Pause pause, String token) {
          Map<String, Object> context = pause.context() == null ? Map.of() : pause.context();
          Map<String, Object> out = new LinkedHashMap<>();
          if (pause.payload() instanceof Map<?, ?> payload
              && SIGNALS.stream().anyMatch(payload::containsKey)) {
            payload.forEach((name, value) -> out.put((String) name, value));
            out.putAll(context);
            return out;
          }
          Map<String, Object> asked = new LinkedHashMap<>();
          asked.put("payload", pause.payload());
          asked.put("transport", "http");
          asked.put("context", context);
          out.put("inputRequired", asked);
          return out;
        }
      };
}
