package dev.atscript.astest;

import dev.atscript.astest.models.*;
import dev.atscript.db.ActionRow;
import dev.atscript.db.ActionRules;
import dev.atscript.db.Database;
import dev.atscript.db.WriteAction;
import dev.atscript.db.WriteRules;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtRefusal;
import dev.atscript.spring.AtTableController;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Writes of who may not write every field, and actions that see less of a row than others. */
final class Limited {
  private Limited() {}

  /** {@code x-keep}: the fields clients may not write. {@code x-action-hide}: those actions do not see. */
  @RestController
  @RequestMapping("/db/lw-docs")
  static class LwDocController extends AtTableController<LwDoc> {
    LwDocController(Database database) {
      super(LwDoc.TYPE, database);
    }

    @Override
    protected WriteRules writeRules() {
      List<String> kept = Request.list("x-keep");
      return new WriteRules() {
        @Override
        public Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
          kept.forEach(path -> drop(row, path));
          return row;
        }

        @Override
        public Set<String> kept() {
          return Set.copyOf(kept);
        }
      };
    }

    private static void drop(Map<?, ?> row, String path) {
      int dot = path.indexOf('.');
      if (dot < 0) {
        row.remove(path);
      } else if (row.get(path.substring(0, dot)) instanceof Map<?, ?> object) {
        drop(object, path.substring(dot + 1));
      }
    }

    @Override
    protected ActionRules actionRules() {
      Map<String, Object> hidden = Request.json("x-action-hide");
      return hidden == null
          ? ActionRules.ALL
          : new ActionRules() {
            @Override
            public boolean visible(String action, String path) {
              return !(hidden.get(action) instanceof List<?> paths && paths.contains(path));
            }
          };
    }

    @PostMapping("/actions/lock")
    @AtAction(value = "lock", label = "Lock", fields = "code")
    Map<String, Object> lock(@ActionId long id) {
      return Map.of("locked", id);
    }

    @PostMapping("/actions/ship")
    @AtAction(value = "ship", label = "Ship", fields = "code")
    Map<String, Object> ship(@ActionId long id) {
      return Map.of("shipped", id);
    }

    @AtRefusal({"lock", "ship"})
    String byCode(ActionRow row) {
      String code = row.string("code");
      return code == null ? null : "Code " + code;
    }
  }
}
