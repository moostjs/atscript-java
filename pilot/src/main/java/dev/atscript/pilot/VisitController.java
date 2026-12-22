package dev.atscript.pilot;

import dev.atscript.db.Database;
import dev.atscript.pilot.models.Visit;
import dev.atscript.spring.AtReadOnlyTableController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/visits")
class VisitController extends AtReadOnlyTableController<Visit> {
  VisitController(Database database) {
    super(Visit.TYPE, database);
  }
}
