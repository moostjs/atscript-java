package dev.atscript.spring;

import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.RequestException;
import dev.atscript.db.TableWriter;
import dev.atscript.db.WriteAction;
import dev.atscript.db.WriteRules;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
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
 *
 * <p>For a view marked {@code @db.view.writable} it reads the view, and writes to its table.
 */
public abstract class AtTableController<T extends AtModel> extends AtReadOnlyTableController<T> {
  private static final Pattern STORED =
      Pattern.compile("\\s*return\\s*=\\s*\"?representation\"?\\s*(;.*)?", Pattern.CASE_INSENSITIVE);

  private final TableWriter writer;

  // (of this only the class is looked at)
  @SuppressWarnings("this-escape")
  protected AtTableController(AtType<T> type, Database database) {
    super(type, database);
    this.writer = new TableWriter(AtTable.of(type.node()), database(), resolver());
  }

  /** What the current request may write. Override it to decide from the signed-in user. */
  protected WriteRules writeRules() {
    return guard() == null
        ? WriteRules.ALL
        : guard().writes(guarded(), Endpoint.Now.of(this));
  }

  private WriteRules writeRules(String endpoint) {
    WriteRules rules = Endpoint.Now.doing(this, endpoint, this::writeRules);
    // (all rules have let the request in: now it is asked whose rows it is about)
    owner();
    return rules;
  }

  @Override
  protected Set<WriteAction> writable() {
    return writes();
  }

  @Override
  final Set<WriteAction> writes() {
    return EnumSet.allOf(WriteAction.class);
  }

  /**
   * Whether an insert may answer with the row it stored, for clients that ask for it by {@code
   * Prefer: return=representation}. Return true only where everyone who may insert rows may read
   * them within {@link #rules()}: a rule for the path or method of reading them is not asked. Where a
   * {@link TableGuard} decides it is asked, and this is not.
   */
  protected boolean returnsStored() {
    return false;
  }

  /** What to store of a body, or an exception. */
  Object sent(WriteAction action, Object body) {
    return body;
  }

  /** Refuses the removal of a row by an exception. {@code id}: a text, or null for one of several fields. */
  void removing(String id) {}

  @Endpoint("insert")
  @PostMapping(path = {"", "/"}, consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<byte[]> insert(@RequestBody byte[] body, HttpServletRequest request) {
    ReadRules rules = rules("insert");
    WriteRules writes = writeRules("insert");
    Map<String, Object> out =
        writer.insert(
            sent(WriteAction.INSERT, parse(body)), request.getQueryString(), rules, writes);
    ResponseEntity.BodyBuilder response =
        ResponseEntity.status(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON);
    if (out.containsKey("insertedId")
        && (guard() != null || returnsStored())
        && asksForStored(request)) {
      Map<String, Object> row = stored(out.get("insertedId"));
      if (row != null) {
        out.put("row", row);
        response.header("Preference-Applied", "return=representation");
      }
    }
    return response.body(json(out));
  }

  private static boolean asksForStored(HttpServletRequest request) {
    String prefer = request.getHeader("Prefer");
    return prefer != null
        && Stream.of(prefer.split(",")).anyMatch(one -> STORED.matcher(one).matches());
  }

  @Endpoint("replace")
  @PutMapping(path = {"", "/"}, consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<byte[]> replace(@RequestBody byte[] body) {
    ReadRules rules = rules("replace");
    WriteRules writes = writeRules("replace");
    return answer(writer.replace(sent(WriteAction.REPLACE, parse(body)), rules, writes));
  }

  @Endpoint("update")
  @PatchMapping(path = {"", "/"}, consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<byte[]> update(@RequestBody byte[] body) {
    ReadRules rules = rules("update");
    WriteRules writes = writeRules("update");
    return answer(writer.update(sent(WriteAction.UPDATE, parse(body)), rules, writes));
  }

  @Endpoint("remove")
  @DeleteMapping("/{id}")
  public ResponseEntity<byte[]> remove(@PathVariable("id") String id) {
    ReadRules rules = rules("remove");
    WriteRules writes = writeRules("remove");
    removing(id);
    return answer(writer.remove(id, rules, writes));
  }

  @Endpoint("removeComposite")
  @DeleteMapping({"", "/"})
  public ResponseEntity<byte[]> removeByKey(HttpServletRequest request) {
    ReadRules rules = rules("removeComposite");
    WriteRules writes = writeRules("removeComposite");
    removing(null);
    return answer(writer.removeByKey(request.getQueryString(), rules, writes));
  }

  static Object parse(byte[] body) {
    try {
      return AtJson.parse(new String(body, StandardCharsets.UTF_8));
    } catch (IllegalArgumentException e) {
      throw RequestException.badRequest("", "Malformed request body", "INVALID_QUERY", null);
    }
  }
}
