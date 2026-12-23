package dev.atscript.pilot;

import dev.atscript.db.Database;
import dev.atscript.pilot.models.TablePreset;
import dev.atscript.spring.AtPresetsController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/presets")
class PresetsController extends AtPresetsController<TablePreset> {
  PresetsController(Database database) {
    super(TablePreset.TYPE, database);
  }

  /** (nobody signs in here, but in the tests with Spring Security) */
  @Override
  protected String currentUser() {
    String user = super.currentUser();
    return user == null ? "guest" : user;
  }
}
