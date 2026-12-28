package dev.atscript.astest;

import dev.atscript.astest.models.*;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.spring.AtTableController;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Unique indexes with a text of the app. */
final class UniqueTexts {
  private UniqueTexts() {}

  @RestController
  @RequestMapping("/db/um-owners")
  static class Owners extends AtTableController<UmOwner> {
    private final Rows<UmOwner> owners;
    private final Rows<UmPet> pets;

    Owners(Database database) {
      super(UmOwner.TYPE, database);
      this.owners = Rows.of(UmOwner.TYPE, database);
      this.pets = Rows.of(UmPet.TYPE, database);
    }

    @PostMapping("/fixture/reset")
    Map<String, Object> reset() {
      pets.removeMany(Map.of());
      owners.removeMany(Map.of());
      owners.insertMany(List.of(Map.of("id", 1), Map.of("id", 2)));
      pets.insertMany(
          List.of(
              Map.of("id", 1, "tag", "A", "ownerId", 1, "name", "Rex", "chip", "c1"),
              Map.of("id", 2, "tag", "B", "ownerId", 1, "name", "Tom")));
      return Map.of("ok", true);
    }
  }

  @RestController
  @RequestMapping("/db/um-pets")
  static class Pets extends AtTableController<UmPet> {
    private final Rows<UmPet> pets;

    Pets(Database database) {
      super(UmPet.TYPE, database);
      this.pets = Rows.of(UmPet.TYPE, database);
    }

    @PostMapping("/fixture/refused")
    Map<String, Object> refused() {
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("insert", entries(() -> pets.insert(pet(3, "A", "Kit", null))));
      out.put(
          "batch", entries(() -> pets.insertMany(List.of(pet(3, "C", "Kit", null), pet(4, "A", "Zoe", null)))));
      out.put("patch", entries(() -> pets.update(Map.of("id", 2, "tag", "A"))));
      out.put("replace", entries(() -> pets.replace(new UmPet(2, "B", 1, "Rex", null, null))));
      out.put("coded", entries(() -> pets.insert(pet(5, "D", "Ivy", "c1"))));
      out.put("key", entries(() -> pets.insert(pet(1, "E", "Max", null))));
      return out;
    }

    private static Map<String, Object> pet(int id, String tag, String name, String chip) {
      Map<String, Object> out = new LinkedHashMap<>(Map.of("id", id, "tag", tag, "ownerId", 2, "name", name));
      if (chip != null) {
        out.put("chip", chip);
      }
      return out;
    }

    private static Object entries(Runnable write) {
      try {
        write.run();
        return "written";
      } catch (RequestException e) {
        return e.body().get("errors");
      }
    }
  }
}
