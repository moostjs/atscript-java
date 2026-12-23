package com.example.shop;

import com.example.shop.models.TablePreset;
import dev.atscript.db.Database;
import dev.atscript.spring.AtPresetsController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/presets")
class PresetsController extends AtPresetsController<TablePreset> {
  PresetsController(Database database) {
    super(TablePreset.TYPE, database);
  }

  /** Nobody signs in here: leave this method out in an application with Spring Security. */
  @Override
  protected String currentUser() {
    return "guest";
  }
}
