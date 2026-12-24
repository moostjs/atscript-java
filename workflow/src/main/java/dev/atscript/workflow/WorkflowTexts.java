package dev.atscript.workflow;

import dev.atscript.AtJson;
import dev.atscript.AtNode;
import dev.atscript.Messages;
import dev.atscript.ValidationError;
import dev.atscript.db.Translation;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** What a client is told, in its language. To be kept, one for each language: it remembers the forms. */
public final class WorkflowTexts {
  /** Texts as they are written. */
  public static final WorkflowTexts PLAIN = new WorkflowTexts(null);

  /** What the parts of forms and finish screens say, by code. */
  private static final Map<String, String> TEMPLATES = templates();

  private final Translation translation;
  private final Map<AtNode, Object> forms = new ConcurrentHashMap<>();

  private WorkflowTexts(Translation translation) {
    this.translation = translation;
  }

  public static WorkflowTexts of(Translation translation) {
    return translation == null ? PLAIN : new WorkflowTexts(translation.and(TEMPLATES));
  }

  private static Map<String, String> templates() {
    try (InputStream in = WorkflowTexts.class.getResourceAsStream("messages.json")) {
      Map<String, String> out = new LinkedHashMap<>();
      ((Map<?, ?>) AtJson.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)))
          .forEach((code, text) -> out.put((String) code, (String) text));
      return out;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** @param type the form as it is written */
  Object form(AtNode form, Map<String, Object> type) {
    return translation == null ? type : forms.computeIfAbsent(form, one -> FormTypes.frozen(translation.form(type)));
  }

  String text(String text) {
    return translation == null ? text : translation.text(text);
  }

  String text(String template, Map<String, Object> params) {
    return translation == null ? Messages.format(template, params) : translation.text(template, params);
  }

  String text(ValidationError error) {
    return translation == null ? error.message() : translation.text(error);
  }
}
