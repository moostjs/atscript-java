package dev.atscript.astest;

import dev.atscript.astest.models.GsAtlasNote;
import dev.atscript.astest.models.ScMongoJob;
import dev.atscript.db.ActionRow;
import dev.atscript.db.Database;
import dev.atscript.db.Tables;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtRefusal;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Actions on rows whose key is made by MongoDB. */
@RestController
@RequestMapping("/db/sc-mongo-jobs")
class MongoJobs extends Actions.Jobs<ScMongoJob> {
  MongoJobs(Database database) {
    super(ScMongoJob.TYPE, database);
    Probes.MORE.put("sc_mongo_jobs", ScMongoJob.TYPE);
    Fixtures.MORE.put("gs-atlas-notes", GsAtlasNote.TYPE);
  }

  @PostMapping("/actions/approve")
  @AtAction(value = "approve", label = "Approve")
  Map<String, Object> approve(@ActionId String id) {
    return Map.of("approved", id);
  }

  @PostMapping("/actions/reopen")
  @AtAction(value = "reopen", label = "Reopen", fields = "status")
  Map<String, Object> reopen(ActionRow row) {
    return Map.of("row", Tables.values(row));
  }

  @PostMapping("/actions/bulk")
  @AtAction(value = "bulk", label = "Bulk")
  Map<String, Object> bulk(@ActionId List<String> ids) {
    return Map.of("ids", ids);
  }

  @AtRefusal("reopen")
  String reopenRefused(ActionRow row) {
    return "open".equals(row.string("status")) ? "Already open" : null;
  }
}
