package dev.atscript.astest;

import dev.atscript.astest.models.*;
import dev.atscript.db.Database;
import dev.atscript.db.QueryKind;
import dev.atscript.db.ReadRules;
import dev.atscript.spring.AtTableController;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables that do not take every control. */
final class Controls {
  private Controls() {}

  @RestController
  @RequestMapping("/db/al-no-nested")
  static class AlNoNestedOrderController extends AtTableController<AlOrder> {
    AlNoNestedOrderController(Database database) {
      super(AlOrder.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return new ReadRules() {
        @Override
        public boolean nestedTotals() {
          return false;
        }
      };
    }
  }

  /** {@code x-deny-controls} names refused controls, {@code x-group-allow} the fields to group by. */
  @RestController
  @RequestMapping("/db/al-policy-orders")
  static class AlPolicyOrderController extends AtTableController<AlOrder> {
    AlPolicyOrderController(Database database) {
      super(AlOrder.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.of(), AlPolicyOrderController::refusal);
    }

    private static String refusal(QueryKind kind, Map<String, Object> controls) {
      String at =
          Request.header("x-trace-controls") == null ? "" : " (" + Rules.name(kind) + ")";
      for (String control : Request.list("x-deny-controls")) {
        if (controls.get(control) != null) {
          return "Control \"" + control + "\" is not allowed for your role" + at;
        }
      }
      List<String> allowed = Request.list("x-group-allow");
      if (!allowed.isEmpty()
          && controls.get("$groupBy") instanceof List<?> groups
          && !allowed.containsAll(groups)) {
        String all = String.join(",", groups.stream().map(String::valueOf).toList());
        return "Grouping by \"" + all + "\" is not allowed" + at;
      }
      return null;
    }
  }
}
