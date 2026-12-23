package dev.atscript.astest;

import dev.atscript.astest.models.*;
import dev.atscript.db.ActionRow;
import dev.atscript.db.ActionRun;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.RowIdUse;
import dev.atscript.db.Rows;
import dev.atscript.db.Tables;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtRefusal;
import dev.atscript.spring.AtTableController;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.context.annotation.Primary;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables whose rows are found by the ids they had before, too. */
final class Renamed {
  private Renamed() {}

  /** The ids now: one that a row has is its own, whoever had it before. */
  private static List<?> current(
      List<?> ids, String field, Rows<?> rows, Rows<RrAlias> aliases, RowIdUse use) {
    return ids.stream()
        .map(
            id -> {
              Object value =
                  !(id instanceof Map<?, ?> key) ? id : key.size() == 1 ? key.get(field) : null;
              if (!(value instanceof String name)
                  || rows.count(use.within(Map.of(field, name))) > 0) {
                return id;
              }
              String target =
                  aliases.first(Map.of("alias", name)).map(RrAlias::target).orElse(null);
              return target == null ? id : id instanceof Map ? Map.of(field, target) : target;
            })
        .toList();
  }

  @Primary
  @RestController
  @RequestMapping("/db/rr-tickets")
  static class RrTicketController extends AtTableController<RrTicket> {
    private final Rows<RrTicket> tickets;
    private final Rows<RrAlias> aliases;

    RrTicketController(Database database) {
      super(RrTicket.TYPE, database);
      this.tickets = Rows.of(RrTicket.TYPE, database);
      this.aliases = Rows.of(RrAlias.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.scope("tenant", "x-tenant"));
    }

    @Override
    protected List<?> resolveRowIds(List<?> ids, RowIdUse use) {
      Traces.add(
          "resolve",
          "purpose", use.purpose().name().toLowerCase(Locale.ROOT),
          "action", use.action(),
          "level", use.level() == null ? null : use.level().name().toLowerCase(Locale.ROOT),
          "ids", ids,
          "overlay", use.scope() != null);
      return current(ids, "code", tickets, aliases, use);
    }

    @PostMapping("/actions/peek")
    @AtAction(value = "peek", label = "Peek")
    Map<String, Object> peek(@ActionId Map<String, Object> id, ActionRun run) {
      return Map.of("peeked", Tables.named(run).get(0));
    }

    @PostMapping("/actions/close")
    @AtAction(value = "close", label = "Close", fields = "status")
    Map<String, Object> close(@ActionId Map<String, Object> id, ActionRun run) {
      return Map.of("closed", Tables.named(run).get(0));
    }

    @PostMapping("/actions/comment")
    @AtAction(value = "comment", label = "Comment")
    Map<String, Object> comment(ActionRow row) {
      return Map.of("commented", row.id().get("id"));
    }

    @PostMapping("/actions/archive")
    @AtAction(value = "archive", label = "Archive", fields = "status")
    Map<String, Object> archive(@ActionId List<Map<String, Object>> ids, ActionRun run) {
      return Map.of("ids", Tables.named(run));
    }

    @PostMapping("/actions/archive-skip")
    @AtAction(
        value = "archiveSkip", label = "Archive (skip)", fields = "status", skipRefused = true)
    Map<String, Object> archiveSkip(@ActionId List<Map<String, Object>> ids, ActionRun run) {
      return Map.of("ids", Tables.named(run), "summary", run.summary());
    }

    @AtRefusal({"close", "archive", "archiveSkip"})
    String closed(ActionRow row) {
      return "closed".equals(row.string("status")) ? "Already closed" : null;
    }
  }

  @RestController
  @RequestMapping("/db/rr-notes")
  static class RrNoteController extends AtTableController<RrNote> {
    private final Rows<RrNote> notes;
    private final Rows<RrAlias> aliases;

    RrNoteController(Database database) {
      super(RrNote.TYPE, database);
      this.notes = Rows.of(RrNote.TYPE, database);
      this.aliases = Rows.of(RrAlias.TYPE, database);
    }

    @Override
    protected List<?> resolveRowIds(List<?> ids, RowIdUse use) {
      return current(ids, "key", notes, aliases, use);
    }

    @PostMapping("/actions/peek")
    @AtAction(value = "peek", label = "Peek")
    Map<String, Object> peek(@ActionId Map<String, Object> id) {
      return Map.of("peeked", id);
    }
  }
}
