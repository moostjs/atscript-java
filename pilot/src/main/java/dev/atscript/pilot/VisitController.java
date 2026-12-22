package dev.atscript.pilot;

import dev.atscript.db.Database;
import dev.atscript.pilot.models.VisitRow;
import dev.atscript.spring.AtTableController;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The visits with the name of the customer: read through a view, written to the table. */
@RestController
@RequestMapping("/api/visits")
class VisitController extends AtTableController<VisitRow> {
  VisitController(Database database) {
    super(VisitRow.TYPE, database);
  }

  @Override
  protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
    for (Map<String, Object> row : rows) {
      long hours = ((Number) row.get("hours")).longValue();
      row.put("until", ((Number) row.get("from")).longValue() + Duration.ofHours(hours).toMillis());
    }
  }

  @Override
  protected boolean returnsStored() {
    return true;
  }
}
