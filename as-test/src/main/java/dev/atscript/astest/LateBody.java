package dev.atscript.astest;

import dev.atscript.astest.models.Plain;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtTableController;
import dev.atscript.spring.LateBodyCheck;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** A table behind a guard that is asked on the headers, and again when the body came late. */
@RestController
@RequestMapping("/db/late-body")
class LateBody extends AtTableController<Plain> {
  private final Rows<Plain> rows;
  private final Guard guard;

  LateBody(Database database, Guard guard) {
    super(Plain.TYPE, database);
    this.rows = Rows.of(Plain.TYPE, database);
    this.guard = guard;
  }

  @PostMapping("/guard/{allowed}")
  Map<String, Object> set(@PathVariable("allowed") String allowed) {
    return guard.set(allowed.equals("on"));
  }

  @GetMapping("/guard")
  Map<String, Object> state() {
    return guard.state();
  }

  @PostMapping("/actions/rename")
  @AtAction(value = "rename", label = "Rename")
  Map<String, Object> rename(@ActionId long id) {
    rows.updateMany(Map.of("id", id), Map.of("name", "lb-renamed"));
    return Map.of("renamed", id);
  }

  @Component
  static class Guard implements HandlerInterceptor, WebMvcConfigurer, LateBodyCheck {
    private boolean allowed = true;
    private int asked;

    synchronized Map<String, Object> set(boolean allowed) {
      this.allowed = allowed;
      asked = 0;
      return state();
    }

    synchronized Map<String, Object> state() {
      return Map.of("allowed", allowed, "asked", asked);
    }

    private synchronized void ask(HttpServletRequest request) {
      if (request.getHeader("x-late-body") == null) {
        return;
      }
      asked++;
      if (!allowed) {
        throw Request.refusal(403, "not allowed any more");
      }
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
      registry
          .addInterceptor(this)
          .addPathPatterns("/db/late-body/**")
          .order(Ordered.HIGHEST_PRECEDENCE);
    }

    @Override
    public boolean preHandle(
        HttpServletRequest request, HttpServletResponse response, Object handler) {
      ask(request);
      return true;
    }

    @Override
    public void checkAgain(HttpServletRequest request, HandlerMethod method) {
      ask(request);
    }
  }

  /**
   * The library asks again when a request took longer than a second. The tests keep a body back for some
   * milliseconds only: their requests are taken for older than they are.
   */
  @Component
  static class Older extends OncePerRequestFilter {
    private static final String BEGAN = "dev.atscript.spring.LateBodies.began";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
      return request.getHeader("x-late-body") == null;
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
      if (!(request.getAttribute(BEGAN) instanceof Long began)) {
        throw new IllegalStateException("The library notes elsewhere when a request began");
      }
      request.setAttribute(BEGAN, began - Duration.ofSeconds(2).toNanos());
      chain.doFilter(request, response);
    }
  }
}
