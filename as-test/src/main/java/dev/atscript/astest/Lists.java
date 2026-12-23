package dev.atscript.astest;

import dev.atscript.astest.models.*;
import dev.atscript.db.ReadRules;
import dev.atscript.spring.AtListController;
import java.util.List;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Values to choose from that are in no table. */
final class Lists {
  private Lists() {}

  @RestController
  @RequestMapping("/db/sc-dict")
  static class ScDictController extends AtListController<ScDict> {
    ScDictController() {
      super(
          ScDict.TYPE,
          List.of(
              new ScDict("a", "Alpha", "t1", "zeta-a"), new ScDict("b", "Beta", "t2", "zeta-b"),
              new ScDict("c", "Gamma", "t1", "omega"), new ScDict("d", "Delta", "t2", "omega")));
    }

    @Override
    protected ReadRules rules() {
      Traces.prepare();
      return Rules.of(Rules.scope("tenant", "x-tenant"));
    }
  }
}
