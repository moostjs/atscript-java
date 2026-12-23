package dev.atscript.astest;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** What controllers were asked during requests that carry a tag in {@code x-trace}. */
@RestController
class Traces {
  private static final Map<String, List<Map<String, Object>>> ALL = new ConcurrentHashMap<>();

  /** {@code pairs} are names and values; a name with null has no value. */
  static void add(String kind, Object... pairs) {
    addTo(Request.current().getRequestURI().split("/")[2], kind, pairs);
  }

  /** {@link #add}, to be read at the path {@code mount}. */
  static void addTo(String mount, String kind, Object... pairs) {
    String tag = Request.header("x-trace");
    if (tag == null) {
      return;
    }
    Map<String, Object> entry = new TreeMap<>(Map.of("tag", tag, "kind", kind));
    for (int i = 0; i < pairs.length; i += 2) {
      entry.put((String) pairs[i], pairs[i + 1]);
    }
    of(mount, tag).add(entry);
  }

  /** Told of a request before anything of it is looked at; {@code x-deny} refuses it. */
  static void prepare() {
    String query = Request.current().getQueryString();
    boolean reads = Request.reads() || Request.endpoint().equals("geo");
    add(
        "prepare",
        "endpoint", Request.endpoint(),
        "controls",
            !reads
                ? null
                : query == null
                    ? List.of()
                    : Arrays.stream(query.split("&"))
                        .filter(part -> part.startsWith("$"))
                        .map(part -> part.split("=")[0])
                        .sorted()
                        .toList());
    if (Request.header("x-deny") != null) {
      throw Request.refusal(403, "denied by prepareRequest");
    }
  }

  private static List<Map<String, Object>> of(String mount, String tag) {
    return ALL.computeIfAbsent(mount + " " + tag, key -> new CopyOnWriteArrayList<>());
  }

  @GetMapping("/db/{mount}/trace/{tag}")
  List<Map<String, Object>> traced(
      @PathVariable("mount") String mount, @PathVariable("tag") String tag) {
    return of(mount, tag);
  }

  @PostMapping("/db/{mount}/trace")
  Map<String, Object> endpoints(
      @PathVariable("mount") String mount, @RequestBody Map<String, String> body) {
    return Map.of(
        "endpoints", of(mount, body.get("tag")).stream().map(one -> one.get("endpoint")).toList());
  }
}
