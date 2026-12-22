package dev.atscript.spring;

import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.TableMeta;
import dev.atscript.db.TableReader;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.DigestUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Serves a table to Atscript clients: {@code /meta} describes it, {@code /query}, {@code /pages} and
 * {@code /one} read it. Extend it, and give the class its path:
 *
 * <pre>{@code
 * @RestController
 * @RequestMapping("/api/customers")
 * class CustomerController extends AtTableController<Customer> {
 *   CustomerController(Database database) {
 *     super(Customer.TYPE, database);
 *   }
 * }
 * }</pre>
 */
public abstract class AtTableController<T extends AtModel> {
  private record Meta(byte[] json, String etag) {}

  private final TableReader reader;

  /** The unrestricted answers, by the path the table is served at. */
  private final Map<String, Meta> metas = new ConcurrentHashMap<>();

  protected AtTableController(AtType<T> type, Database database) {
    this.reader = new TableReader(AtTable.of(type.node()), database);
  }

  /** What the current request may see. Override it to decide from the signed-in user. */
  protected ReadRules rules() {
    return ReadRules.ALL;
  }

  @GetMapping("/meta")
  public ResponseEntity<byte[]> meta(HttpServletRequest request) {
    String uri = request.getRequestURI();
    String path = uri.substring(0, uri.length() - "/meta".length());
    ReadRules rules = rules();
    Meta meta =
        rules == ReadRules.ALL
            ? metas.computeIfAbsent(path, at -> describe(at, rules))
            : describe(path, rules);
    // (a client asks again each time, and is told when nothing changed)
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .cacheControl(CacheControl.noCache().cachePrivate())
        .varyBy("Authorization", "Cookie")
        .eTag(meta.etag)
        .body(meta.json);
  }

  private Meta describe(String path, ReadRules rules) {
    byte[] json = json(TableMeta.of(reader.table(), path, rules));
    return new Meta(json, "W/\"" + DigestUtils.md5DigestAsHex(json) + "\"");
  }

  @GetMapping("/query")
  public ResponseEntity<byte[]> query(HttpServletRequest request) {
    Object answer = reader.query(request.getQueryString(), rules());
    return answer instanceof Long count
        ? ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(json(count))
        : answer(answer);
  }

  @GetMapping("/pages")
  public ResponseEntity<byte[]> pages(HttpServletRequest request) {
    return answer(reader.pages(request.getQueryString(), rules()));
  }

  @GetMapping("/one/{id}")
  public ResponseEntity<byte[]> one(@PathVariable String id, HttpServletRequest request) {
    return answer(reader.one(id, request.getQueryString(), rules()));
  }

  @GetMapping("/one")
  public ResponseEntity<byte[]> one(HttpServletRequest request) {
    return answer(reader.one(request.getQueryString(), rules()));
  }

  private static ResponseEntity<byte[]> answer(Object body) {
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(json(body));
  }

  private static byte[] json(Object value) {
    return AtJson.write(value).getBytes(StandardCharsets.UTF_8);
  }
}
