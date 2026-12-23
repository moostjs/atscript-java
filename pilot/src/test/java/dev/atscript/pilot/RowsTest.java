package dev.atscript.pilot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.atscript.db.AtColumn;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.Sql;
import dev.atscript.db.TableReader;
import dev.atscript.db.TableWriter;
import dev.atscript.db.Take;
import dev.atscript.db.WriteRules;
import dev.atscript.pilot.models.Customer;
import dev.atscript.pilot.models.VisitRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** What the application itself asks of a table, and the statements it comes to. */
class RowsTest {
  private static final Map<String, Object> ROW =
      Map.of(
          "id", 7L, "name", "Ann", "email", "ann@example.com", "level", "gold", "newsletter", true,
          "address__city", "Utrecht", "address__country", "NL", "stays", 3L, "spent", "10.50");

  private final List<String> statements = new ArrayList<>();
  private int transactions;

  private final Database database =
      new Database() {
        @Override
        public List<Object[]> select(Sql sql, List<AtColumn> columns) {
          statements.add(sql.text() + " " + sql.params());
          return List.<Object[]>of(columns.stream().map(c -> ROW.get(c.name())).toArray());
        }

        @Override
        public long count(Sql sql) {
          return 1;
        }

        @Override
        public long update(Sql sql) {
          statements.add(sql.text() + " " + sql.params());
          return 1;
        }

        @Override
        public <T> T transaction(Supplier<T> work) {
          transactions++;
          return work.get();
        }

        @Override
        public String columnType(AtTable table, AtColumn column) {
          return column.sqlType();
        }
      };

  private final Rows<Customer> customers = Rows.of(Customer.TYPE, database);

  @Test
  void readsRecords() {
    Customer ann = customers.first(Map.of("id", 7)).orElseThrow();
    assertEquals("Ann", ann.name());
    assertEquals(Customer.Level.GOLD, ann.level());
    assertEquals("Utrecht", ann.address().city());
    statements.clear();
    customers.find(Map.of("level", "gold"), Take.first(20).byDescending("stays").skip(40));
    String asked = statements.get(0);
    assertEquals(
        "ORDER BY \"stays\" DESC, \"id\" DESC LIMIT ? OFFSET ? [gold, 20, 40]",
        asked.substring(asked.indexOf("ORDER BY")).replaceAll("\\$\\d", "?"));
  }

  /** One statement for all rows, and no transaction for it. */
  @Test
  void changesManyRowsAtOnce() {
    var changed = customers.updateMany(Map.of("level", "gold"), Map.of("newsletter", false));
    assertEquals(new Rows.Changed(1, 1), changed);
    assertEquals(
        List.of("UPDATE \"customers\" SET \"newsletter\" = ? WHERE \"level\" = ? [false, gold]"),
        statements);
    assertEquals(0, transactions);
  }

  /** The rows are picked first: only those are removed, and only while they still match. */
  @Test
  void removesSomeAtATime() {
    assertEquals(1, customers.removeMany(Map.of("level", "gold"), Take.first(500).by("stays")));
    assertEquals(
        "SELECT \"id\" FROM \"customers\" WHERE \"level\" = ? ORDER BY \"stays\" ASC, \"id\" ASC"
            + " LIMIT 500 FOR UPDATE [gold]",
        statements.get(0));
    assertEquals(
        "DELETE FROM \"customers\" WHERE \"level\" = ? AND \"id\" = ? [gold, 7]",
        statements.get(1));
    assertEquals(1, transactions);
  }

  /** A rule with a wrong name fails, whatever the database would make of it. */
  @Test
  void refusesRulesThatNameNoField() {
    ReadRules rules =
        new ReadRules() {
          @Override
          public Map<String, Object> scope() {
            return Map.of("levle", Map.of("$ne", "gold"));
          }
        };
    AtTable table = AtTable.of(Customer.TYPE.node());
    assertThrows(
        IllegalArgumentException.class, () -> new TableReader(table, database).query("", rules));
    assertThrows(
        IllegalArgumentException.class,
        () -> new TableWriter(table, database).remove("7", rules, WriteRules.ALL));
    assertEquals(List.of(), statements);
  }

  @Test
  void refusesWhatIsNotMeant() {
    Map<String, Object> all = Map.of();
    assertThrows(
        IllegalArgumentException.class, () -> customers.removeMany(all, Take.ALL.by("stays")));
    assertThrows(
        IllegalArgumentException.class, () -> customers.removeMany(all, Take.first(1).skip(1)));
    assertThrows(
        RequestException.class, () -> customers.find(all, Take.first(1).by("nothing")));
    assertThrows(
        RequestException.class,
        () -> customers.updateMany(all, Map.of("visits", Map.of("$insert", List.of()))));
    // (a filter by a wrong name must never become one for all rows)
    assertThrows(RequestException.class, () -> customers.removeMany(Map.of("levle", "gold")));
    assertThrows(
        RequestException.class,
        () -> customers.updateMany(Map.of("levle", "gold"), Map.of("newsletter", false)));
    for (Object value : List.of(Map.of("$ne", "gold"), Map.of("$exists", false))) {
      assertThrows(
          RequestException.class,
          () -> customers.removeMany(Map.of("$or", List.of(Map.of("levle", value)))));
    }
    assertThrows(
        RequestException.class,
        () ->
            customers.removeMany(
                Map.of("visits", Map.of("$some", Map.of("rooom", Map.of("$ne", "quiet"))))));
    assertThrows(UnsupportedOperationException.class, () -> customers.touch(List.of()));
    Rows<VisitRow> visits = Rows.of(VisitRow.TYPE, database);
    assertThrows(UnsupportedOperationException.class, () -> visits.removeMany(all));
    assertEquals(List.of(), statements);
  }
}
