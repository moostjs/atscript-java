package dev.atscript.astest;

import dev.atscript.astest.models.*;
import dev.atscript.db.Database;
import dev.atscript.spring.AtTableController;
import java.util.Map;
import org.springframework.context.annotation.Primary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables others refer to: which path do they give? */
final class Paths {
  private Paths() {}

  @Primary
  @RestController
  @RequestMapping("/db/hp/tickets")
  static class HpTicketController extends AtTableController<HpTicket> {
    HpTicketController(Database database) {
      super(HpTicket.TYPE, database);
    }
  }

  @RestController
  @RequestMapping("/db/hp-paths")
  static class HpPathController extends AtTableController<HpPath> {
    private final HpTicketController tickets;

    HpPathController(Database database, HpTicketController tickets) {
      super(HpPath.TYPE, database);
      this.tickets = tickets;
    }

    @GetMapping("/ticket-ctl")
    Map<String, Object> injected() {
      return Map.of("injected", tickets != null);
    }
  }

  @RestController
  @RequestMapping("/db/hp-param/{tenant}")
  static class HpParamController extends AtTableController<HpParam> {
    HpParamController(Database database) {
      super(HpParam.TYPE, database);
    }
  }
}
