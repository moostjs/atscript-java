package dev.atscript.spring;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.Database;
import dev.atscript.db.QueryKind;
import dev.atscript.db.ReadRules;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.WriteAction;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Keeps the presets that users save in the tables of the UI, their preset to start with, and their
 * preferences for the app. The model of its table is in {@code @atscript/java/presets}:
 *
 * <pre>{@code
 * import { AsPresetEntry } from '@atscript/java/presets'
 *
 * @db.table 'as_presets'
 * export interface TablePreset extends AsPresetEntry {}
 * }</pre>
 *
 * <pre>{@code
 * @RestController
 * @RequestMapping("/api/presets")
 * class PresetsController extends AtPresetsController<TablePreset> {
 *   PresetsController(Database database) {
 *     super(TablePreset.TYPE, database);
 *   }
 * }
 * }</pre>
 *
 * <p>Users see their own rows and the presets others made public, and change only their own.
 */
public abstract class AtPresetsController<T extends AtModel> extends AtTableController<T> {
  private final PresetWrites writes;

  /**
   * What the current user may do with the presets of a table.
   *
   * @param aspects what a preset can hold: a client leaves out what is not here
   */
  public record Capabilities(
      boolean canPublish, int presetLimit, String userId, List<String> aspects) {}

  // (it is asked only when a request comes)
  @SuppressWarnings("this-escape")
  protected AtPresetsController(AtType<T> type, Database database) {
    super(type, database);
    this.writes = new PresetWrites(Rows.of(type, database()), this);
  }

  /**
   * Who is signed in, or null for nobody. By default this is the name Spring Security has for the
   * user. It is stored with the presets, so it must not change for a user, and nobody else may get it.
   */
  protected String currentUser() {
    RequestAttributes request = RequestContextHolder.getRequestAttributes();
    return request instanceof ServletRequestAttributes servlet
        ? servlet.getRequest().getRemoteUser()
        : null;
  }

  /** How many presets a user may have for a table. Those there are stay when it is lowered. */
  protected int presetLimit(String app, String tableKey, String user) {
    return 10;
  }

  /** Whether a user may make presets for others. Those that are public stay so when it is taken away. */
  protected boolean canPublish(String app, String tableKey, String user) {
    return true;
  }

  /** The name others see on the public presets of a user; null for what {@link #currentUser} gives. */
  protected String userLabel(String user) {
    return null;
  }

  final String user() {
    String user = currentUser();
    if (user == null || user.isEmpty()) {
      throw RequestException.unauthorized("Sign in to use presets", "NOT_SIGNED_IN");
    }
    return user;
  }

  @GetMapping("/capabilities")
  public Capabilities capabilities(
      @RequestParam(name = "app", required = false) String app,
      @RequestParam(name = "tableKey", required = false) String tableKey) {
    String user = user();
    PresetWrites.require(app, "'app' query param is required", "missing_scope");
    PresetWrites.require(tableKey, "'tableKey' query param is required", "missing_scope");
    return new Capabilities(
        canPublish(app, tableKey, user), presetLimit(app, tableKey, user), user, PresetWrites.ASPECTS);
  }

  /** The rows of the user, and the public presets. */
  @Override
  protected final ReadRules rules() {
    ReadRules rules = super.rules();
    return new ReadRules() {
      @Override
      public Map<String, Object> scope() {
        Map<String, Object> own =
            Map.of(
                "$or",
                List.of(Map.of("user", user()), Map.of("type", "preset", "public", true)));
        Map<String, Object> given = rules.scope();
        return given == null ? own : Map.of("$and", List.of(own, given));
      }

      @Override
      public boolean visible(String path) {
        return rules.visible(path);
      }

      @Override
      public boolean given(String path) {
        return rules.given(path);
      }

      @Override
      public boolean namesFields() {
        return rules.namesFields();
      }

      @Override
      public Map<String, Object> scope(String relation) {
        return rules.scope(relation);
      }

      @Override
      public String controls(QueryKind kind, Map<String, Object> controls) {
        return rules.controls(kind, controls);
      }

      @Override
      public void uses(String relation) {
        rules.uses(relation);
      }

      @Override
      public boolean nestedTotals() {
        return rules.nestedTotals();
      }

      @Override
      public ReadRules related(String relation) {
        return rules.related(relation);
      }
    };
  }

  /** A user reads back what they stored. */
  @Override
  protected boolean returnsStored() {
    return true;
  }

  @Override
  public ResponseEntity<byte[]> query(HttpServletRequest request) {
    PresetScope.check(request.getQueryString());
    return super.query(request);
  }

  @Override
  public ResponseEntity<byte[]> pages(HttpServletRequest request) {
    PresetScope.check(request.getQueryString());
    return super.pages(request);
  }

  @Override
  final Object sent(WriteAction action, Object body) {
    return writes.sent(action, body);
  }

  @Override
  final void removing(String id) {
    writes.removing(id);
  }
}
