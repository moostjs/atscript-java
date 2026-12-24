package dev.atscript.astest;

import dev.atscript.astest.models.*;
import dev.atscript.db.ActionRules;
import dev.atscript.db.Database;
import dev.atscript.db.QueryKind;
import dev.atscript.db.ReadRules;
import dev.atscript.spring.AtReadOnlyTableController;
import dev.atscript.spring.AtTableController;
import java.util.Map;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables some fields or rows of which are hidden. */
final class Hidden {
  private Hidden() {}

  @RestController
  @RequestMapping("/db/hidden-tasks")
  static class HiddenFieldTaskController extends AtTableController<Task> {
    HiddenFieldTaskController(Database database) {
      super(Task.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.without("description", "createdAt", "assignee"));
    }
  }

  @RestController
  @RequestMapping("/db/hidden-users")
  static class HiddenEmailUserController extends AtTableController<User> {
    HiddenEmailUserController(Database database) {
      super(User.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.without("email"));
    }
  }

  @RestController
  @RequestMapping("/db/hidden-password-docs")
  static class HiddenLeafPasswordDocController extends AtTableController<PasswordDoc> {
    HiddenLeafPasswordDocController(Database database) {
      super(PasswordDoc.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.without("password.hash"));
    }
  }

  @RestController
  @RequestMapping("/db/scoped-tasks")
  static class ScopedTaskController extends AtTableController<Task> {
    ScopedTaskController(Database database) {
      super(Task.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Map.of("projectId", 1));
    }
  }

  @RestController
  @RequestMapping("/db/nor-tasks")
  static class NorTaskController extends AtTableController<Task> {
    NorTaskController(Database database) {
      super(Task.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Map.of("$not", Map.of("status", "done")));
    }
  }

  @RestController
  @RequestMapping("/db/ae-hidden-lines")
  static class AeHiddenLineController extends AtTableController<AeLine> {
    AeHiddenLineController(Database database) {
      super(AeLine.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.without("qty"));
    }
  }

  @RestController
  @RequestMapping("/db/al-hidden-orders")
  static class AlHiddenOrderController extends AtTableController<AlOrder> {
    AlHiddenOrderController(Database database) {
      super(AlOrder.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.without("cost"));
    }
  }

  @RestController
  @RequestMapping("/db/vh-hidden-items")
  static class VhHiddenItemController extends AtTableController<VhItem> {
    VhHiddenItemController(Database database) {
      super(VhItem.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.without("hidden"));
    }
  }

  @RestController
  @RequestMapping("/db/vh-scoped-items")
  static class VhScopedItemController extends AtTableController<VhItem> {
    VhScopedItemController(Database database) {
      super(VhItem.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Map.of("tenant", "t1"));
    }
  }

  @RestController
  @RequestMapping("/db/cx-queue-scoped")
  static class CxQueueScopedController extends AtReadOnlyTableController<CxTicketQueue> {
    CxQueueScopedController(Database database) {
      super(CxTicketQueue.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  @RestController
  @RequestMapping("/db/sc-dc-orders")
  static class ScDcOrderController extends AtTableController<DcOrder> {
    ScDcOrderController(Database database) {
      super(DcOrder.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  @RestController
  @RequestMapping("/db/sc-spots")
  static class ScSpotController extends AtTableController<ScSpot> {
    ScSpotController(Database database) {
      super(ScSpot.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      Traces.prepare();
      return Rules.of(
          Rules.of(),
          (kind, controls) -> {
            String name = Rules.name(kind);
            Traces.add("validate", "type", name);
            if (Request.list("x-reject-controls").contains(name)) {
              return "controls rejected for " + name;
            }
            if (kind == QueryKind.QUERY && Request.header("x-limit") != null) {
              controls.put("$limit", Integer.valueOf(Request.header("x-limit")));
            }
            return null;
          });
    }

    @Override
    protected ActionRules actionRules() {
      if (Request.endpoint().equals("metaForm")) {
        Traces.prepare();
      }
      return ActionRules.ALL;
    }
  }

  @RestController
  @RequestMapping("/db/sc-slugs")
  static class ScSlugController extends AtTableController<ScSlug> {
    ScSlugController(Database database) {
      super(ScSlug.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.scope("tenant", "x-tenant"));
    }
  }

  @RestController
  @RequestMapping("/db/ns-fallback")
  static class NsFallbackController extends AtTableController<NsFallbackItem> {
    NsFallbackController(Database database) {
      super(NsFallbackItem.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  @RestController
  @RequestMapping("/db/ns-native")
  static class NsNativeController extends AtTableController<NsNativeItem> {
    NsNativeController(Database database) {
      super(NsNativeItem.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  @RestController
  @RequestMapping("/db/ns-codes")
  static class NsCodesController extends AtTableController<NsCode> {
    NsCodesController(Database database) {
      super(NsCode.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  @RestController
  @RequestMapping("/db/np-codes")
  static class NpCodesController extends AtTableController<NpCode> {
    NpCodesController(Database database) {
      super(NpCode.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  @RestController
  @RequestMapping("/db/np-items")
  static class NpItemsController extends AtTableController<NpItem> {
    NpItemsController(Database database) {
      super(NpItem.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  @RestController
  @RequestMapping("/db/np-native-items")
  static class NpNativeItemsController extends AtTableController<NpNativeItem> {
    NpNativeItemsController(Database database) {
      super(NpNativeItem.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  @RestController
  @RequestMapping("/db/np-native-codes")
  static class NpNativeCodesController extends AtTableController<NpNativeCode> {
    NpNativeCodesController(Database database) {
      super(NpNativeCode.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  @RestController
  @RequestMapping("/db/np-code-view")
  static class NpCodeViewController extends AtReadOnlyTableController<NpCodeView> {
    NpCodeViewController(Database database) {
      super(NpCodeView.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  @RestController
  @RequestMapping("/db/sn-docs")
  static class SnDocsController extends AtTableController<SnDoc> {
    SnDocsController(Database database) {
      super(SnDoc.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(path -> !Request.names("x-hide", path) && !Request.names("x-mask", path));
    }
  }

  @RestController
  @RequestMapping("/db/sn-ru")
  static class SnRuController extends AtTableController<SnRu> {
    SnRuController(Database database) {
      super(SnRu.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(path -> !Request.names("x-hide", path) && !Request.names("x-mask", path));
    }
  }

  @RestController
  @RequestMapping("/db/sn-classic")
  static class SnClassicController extends AtTableController<SnClassic> {
    SnClassicController(Database database) {
      super(SnClassic.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(path -> !Request.names("x-hide", path) && !Request.names("x-mask", path));
    }
  }

  @RestController
  @RequestMapping("/db/mc-items")
  static class McItemController extends AtTableController<McItem> {
    McItemController(Database database) {
      super(McItem.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.scope("tenant", "x-tenant"));
    }
  }

  @RestController
  @RequestMapping("/db/mc-item-list")
  static class McItemListController extends AtReadOnlyTableController<McItemList> {
    McItemListController(Database database) {
      super(McItemList.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.scope("tenant", "x-tenant"));
    }
  }
}
