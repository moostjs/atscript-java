package dev.atscript.astest;

import static dev.atscript.astest.Fixtures.json;
import static dev.atscript.astest.Fixtures.parse;
import static dev.atscript.astest.Fixtures.table;

import dev.atscript.AtType;
import dev.atscript.astest.models.*;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.Tables;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Totals of groups inside of several groups, by queries as they are. */
@RestController
@RequestMapping("/db/lv-probes")
class Levels {
  private static final Map<String, AtType<?>> TABLES =
      Map.of("lv_sales", LvSale.TYPE, "lv_shops", LvShop.TYPE);

  private final Tables tables;

  Levels(Database database) {
    this.tables = new Tables(database);
  }

  private static AtTable of(Map<?, ?> body) {
    return table(TABLES.get((String) body.get("table")));
  }

  @PostMapping("/seed")
  ResponseEntity<byte[]> seed(@RequestBody byte[] raw) {
    Map<?, ?> body = (Map<?, ?>) parse(raw);
    tables.delete(of(body), Map.of());
    tables.insertAll(of(body), body.get("rows"));
    return json("ok");
  }

  @PostMapping("/aggregate")
  @SuppressWarnings("unchecked")
  ResponseEntity<byte[]> aggregate(@RequestBody byte[] raw) {
    Map<?, ?> body = (Map<?, ?>) parse(raw);
    Map<String, Object> query = (Map<String, Object>) body.get("query");
    return json(
        tables.query(
            of(body),
            (Map<String, Object>) query.getOrDefault("filter", Map.of()),
            (Map<String, Object>) query.get("controls")));
  }
}
