package dev.atscript.spring;

import dev.atscript.Translator;
import dev.atscript.db.Languages;
import dev.atscript.db.Translation;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpHeaders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;
import org.springframework.web.servlet.support.RequestContextUtils;

/**
 * Finds the language of a request, for an app with a {@link Translator}: the one its {@link
 * LocaleResolver} tells, by default the best for the {@code Accept-Language} header.
 */
public final class Translating {
  private static final String CURRENT = Translating.class.getName();

  private final Translator translator;
  private final Map<String, Translation> all = new ConcurrentHashMap<>();

  /** {@code translator} is null for an app without one. */
  Translating(Translator translator) {
    this.translator = translator;
    if (translator != null && translator.languages().isEmpty()) {
      throw new IllegalStateException("The Translator has no languages");
    }
  }

  /** The translation for the current request, or null where texts are told as they are written. */
  public Translation current() {
    if (translator == null
        || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes now)) {
      return null;
    }
    HttpServletRequest request = now.getRequest();
    Translation out = (Translation) request.getAttribute(CURRENT);
    if (out == null) {
      out = all.computeIfAbsent(language(now), name -> new Translation(translator, name));
      request.setAttribute(CURRENT, out);
    }
    return out;
  }

  private String language(ServletRequestAttributes now) {
    List<String> languages = translator.languages();
    if (languages.size() == 1) {
      return languages.get(0);
    }
    HttpServletRequest request = now.getRequest();
    LocaleResolver resolver = RequestContextUtils.getLocaleResolver(request);
    if (resolver != null && !(resolver instanceof AcceptHeaderLocaleResolver)) {
      return Languages.best(languages, resolver.resolveLocale(request).toLanguageTag());
    }
    if (now.getResponse() != null) {
      now.getResponse().addHeader(HttpHeaders.VARY, HttpHeaders.ACCEPT_LANGUAGE);
    }
    return Languages.best(languages, request.getHeader(HttpHeaders.ACCEPT_LANGUAGE));
  }

  String text(String text) {
    Translation translation = text == null || text.isEmpty() ? null : current();
    return translation == null ? text : translation.text(text);
  }

  /**
   * The translation for the body of an error, or null. One an {@link InnerRequest} is answered with stays:
   * what comes of rows is told as it is written, and the client reads the code.
   */
  Translation answering(HttpServletRequest request) {
    return InnerRequest.progress(request) == null ? current() : null;
  }

  Map<String, Object> error(Map<String, Object> body, HttpServletRequest request) {
    Translation translation = answering(request);
    return translation == null ? body : translation.error(body);
  }
}
