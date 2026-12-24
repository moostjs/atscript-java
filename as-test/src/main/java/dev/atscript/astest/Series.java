package dev.atscript.astest;

import dev.atscript.astest.models.TsReading;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.db.WriteRules;
import dev.atscript.spring.AtTableController;
import java.util.Map;
import org.springframework.context.annotation.Primary;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A time series, whose rows are only inserted. */
final class Series {
  private Series() {}

  @Primary
  @RestController
  @RequestMapping("/db/ts-readings")
  static class TsReadingController extends AtTableController<TsReading> {
    private final Rows<TsReading> rows;

    TsReadingController(Database database) {
      super(TsReading.TYPE, database);
      this.rows = Rows.of(TsReading.TYPE, database);
    }

    /** The way for a client to delete rows: a window of one sensor. */
    @PostMapping("/window/delete")
    ResponseEntity<byte[]> deleteWindow(@RequestBody byte[] raw) {
      Map<?, ?> window = (Map<?, ?>) Fixtures.parse(raw);
      long count =
          rows.removeMany(
              Map.of(
                  "sensorId", window.get("sensorId"),
                  "at", Map.of("$gte", window.get("from"), "$lt", window.get("to"))));
      return Fixtures.json(Map.of("deletedCount", count));
    }
  }

  /** With a look at the stored rows, which a series cannot serve. */
  @RestController
  @RequestMapping("/db/ts-readings-checked")
  static class TsCheckedReadingController extends AtTableController<TsReading> {
    TsCheckedReadingController(Database database) {
      super(TsReading.TYPE, database);
    }

    @Override
    protected WriteRules writeRules() {
      return new WriteRules() {
        @Override
        public Check check() {
          return written -> {};
        }
      };
    }
  }

  @RestController
  @RequestMapping("/db/ts-readings-guarded")
  static class TsGuardedReadingController extends AtTableController<TsReading> {
    TsGuardedReadingController(Database database) {
      super(TsReading.TYPE, database);
    }

    @Override
    protected WriteRules writeRules() {
      return new WriteRules() {
        @Override
        public Guard guard() {
          return writing -> {
            if (writing.rows().stream().anyMatch(row -> "forbidden".equals(row.get("channel")))) {
              throw Request.refusal(403, "Forbidden");
            }
          };
        }
      };
    }
  }
}
