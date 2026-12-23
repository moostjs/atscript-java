package dev.atscript.astest;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.astest.models.*;
import dev.atscript.db.ActionRules;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtTableController;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables whose clients filter by related rows. */
final class Relations {
  private Relations() {}

  /**
   * {@code x-hide}: hidden fields. {@code x-filter}: the rows there are. {@code x-overlay}: the
   * related rows filters see, by the path of the relation; {@code x-with-scope}: those that are loaded.
   */
  abstract static class Related<T extends AtModel> extends AtTableController<T> {
    Related(AtType<T> type, Database database) {
      super(type, database);
    }

    @Override
    protected ReadRules rules() {
      Map<String, Object> filter = Request.json("x-filter");
      Map<String, Object> seen = Request.json("x-overlay");
      Map<String, Object> loaded = Request.json("x-with-scope");
      return new ReadRules() {
        @Override
        public boolean visible(String path) {
          return !Request.names("x-hide", path);
        }

        @Override
        public Map<String, Object> scope() {
          return filter;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Map<String, Object> scope(String relation) {
          Object of = seen == null ? null : seen.get(relation);
          of = of == null && loaded != null ? loaded.get(relation) : of;
          return (Map<String, Object>) of;
        }
      };
    }
  }

  @RestController
  @RequestMapping("/db/rf-issues")
  static class RfIssueController extends Related<RfIssue> {
    RfIssueController(Database database) {
      super(RfIssue.TYPE, database);
    }

    @Override
    protected ActionRules actionRules() {
      List<String> teams = Request.list("x-row-scope");
      return new ActionRules() {
        @Override
        public Map<String, Object> scope(String action) {
          return teams.isEmpty()
              ? null
              : Map.of(
                  "ticketPlain",
                  Map.of("$some", Map.of("teamId", Map.of("$in", teams), "status", "open")));
        }
      };
    }

    @PostMapping("/actions/resolve")
    @AtAction(value = "resolve", label = "Resolve")
    Map<String, Object> resolve(@ActionId long id) {
      return Map.of("resolved", id);
    }
  }

  @RestController
  @RequestMapping("/db/rf-teams")
  static class RfTeamController extends Related<RfTeam> {
    RfTeamController(Database database) {
      super(RfTeam.TYPE, database);
    }
  }

  @RestController
  @RequestMapping("/db/rf-tickets")
  static class RfTicketController extends Related<RfTicket> {
    RfTicketController(Database database) {
      super(RfTicket.TYPE, database);
    }
  }

  @RestController
  @RequestMapping("/db/rf-labels")
  static class RfLabelController extends Related<RfLabel> {
    RfLabelController(Database database) {
      super(RfLabel.TYPE, database);
    }
  }

  @RestController
  @RequestMapping("/db/rf-ticket-labels")
  static class RfTicketLabelController extends Related<RfTicketLabel> {
    RfTicketLabelController(Database database) {
      super(RfTicketLabel.TYPE, database);
    }
  }

  @RestController
  @RequestMapping("/db/rf-boards")
  static class RfBoardController extends Related<RfBoard> {
    RfBoardController(Database database) {
      super(RfBoard.TYPE, database);
    }
  }

  @RestController
  @RequestMapping("/db/rf-cards")
  static class RfCardController extends Related<RfCard> {
    RfCardController(Database database) {
      super(RfCard.TYPE, database);
    }
  }

  @RestController
  @RequestMapping("/db/rf-notes")
  static class RfNoteController extends Related<RfNote> {
    RfNoteController(Database database) {
      super(RfNote.TYPE, database);
    }
  }

  @RestController
  @RequestMapping("/db/rf-tags")
  static class RfTagController extends Related<RfTag> {
    RfTagController(Database database) {
      super(RfTag.TYPE, database);
    }
  }

  @RestController
  @RequestMapping("/db/rf-tag-uses")
  static class RfTagUseController extends Related<RfTagUse> {
    RfTagUseController(Database database) {
      super(RfTagUse.TYPE, database);
    }
  }
}
