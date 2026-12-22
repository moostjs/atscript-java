package dev.atscript.spring;

import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import dev.atscript.db.TableWriter;
import dev.atscript.db.WriteAction;
import dev.atscript.db.WriteRules;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * Lets Atscript clients read and write a table: beside what {@link AtReadOnlyTableController}
 * answers, POST inserts rows, PUT replaces, PATCH changes and DELETE removes them. Extend it, and
 * give the class its path:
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
public abstract class AtTableController<T extends AtModel> extends AtReadOnlyTableController<T> {
  private final TableWriter writer;

  protected AtTableController(AtType<T> type, Database database) {
    super(type, database);
    this.writer = new TableWriter(AtTable.of(type.node()), database);
  }

  /** What the current request may write. Override it to decide from the signed-in user. */
  protected WriteRules writeRules() {
    return WriteRules.ALL;
  }

  @Override
  protected Set<WriteAction> writable() {
    return EnumSet.allOf(WriteAction.class);
  }

  @PostMapping(path = {"", "/"}, consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<byte[]> insert(@RequestBody byte[] body, HttpServletRequest request) {
    Object stored = writer.insert(parse(body), request.getQueryString(), rules(), writeRules());
    return ResponseEntity.status(HttpStatus.CREATED)
        .contentType(MediaType.APPLICATION_JSON)
        .body(json(stored));
  }

  @PutMapping(path = {"", "/"}, consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<byte[]> replace(@RequestBody byte[] body) {
    return answer(writer.replace(parse(body), rules(), writeRules()));
  }

  @PatchMapping(path = {"", "/"}, consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<byte[]> update(@RequestBody byte[] body) {
    return answer(writer.update(parse(body), rules(), writeRules()));
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<byte[]> remove(@PathVariable String id) {
    return answer(writer.remove(id, rules(), writeRules()));
  }

  @DeleteMapping({"", "/"})
  public ResponseEntity<byte[]> removeByKey(HttpServletRequest request) {
    return answer(writer.removeByKey(request.getQueryString(), rules(), writeRules()));
  }

  private static Object parse(byte[] body) {
    try {
      return AtJson.parse(new String(body, StandardCharsets.UTF_8));
    } catch (IllegalArgumentException e) {
      throw RequestException.badRequest("", "Malformed request body", "INVALID_QUERY", null);
    }
  }
}
