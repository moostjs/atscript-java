package dev.atscript.pilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.atscript.db.ActionRules;
import dev.atscript.db.ActionSource;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.TableAction;
import dev.atscript.db.TableAction.Level;
import dev.atscript.db.TableActions;
import dev.atscript.db.TableReader;
import dev.atscript.pilot.models.Customer;
import dev.atscript.pilot.models.Visit;
import dev.atscript.pilot.models.VisitRow;
import dev.atscript.spring.AtscriptAutoConfiguration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** What is wrong with the actions a view offers is told when the app starts. */
class OfferedActionsConfigTest {
  private final Database database = Mockito.mock(Database.class);

  private static TableAction action(Level level, String name) {
    return TableAction.of(level, name, name).path("/actions/" + name).build();
  }

  private TableActions of(AtTable table, TableAction... actions) {
    return new TableReader(
            table, database, List.of(actions), () -> null, (rows, fields) -> {}, null, null)
        .actions();
  }

  private final TableActions visits =
      of(AtTable.of(VisitRow.TYPE.node()), action(Level.ROW, "move"));
  private final TableActions customers =
      of(
          AtTable.of(Customer.TYPE.node()),
          action(Level.ROW, "greet"),
          action(Level.ROWS, "move"),
          action(Level.TABLE, "count"));

  private void offer(TableActions table, List<String> names, Map<String, String> ids) {
    visits.offer(
        List.of(
            new ActionSource(
                table, "/t", names, ids,
                () -> new ActionSource.Access(ReadRules.ALL, ActionRules.ALL))));
  }

  @Test
  void refusesWhatDoesNotFit() {
    Map<String, String> id = Map.of("id", "customerId");
    assertThatThrownBy(() -> offer(customers, List.of("greet"), Map.of()))
        .hasMessage(
            "\"visit_rows\" cannot offer the actions of \"customers\": no field shows its \"id\", so"
                + " say which field to take");
    assertThatThrownBy(() -> offer(customers, List.of("greet"), Map.of("name", "customerName")))
        .hasMessageContaining("[name] is no key of it");
    assertThatThrownBy(() -> offer(customers, List.of("greet"), Map.of("id", "until")))
        .hasMessageContaining("there is no field \"until\"");
    assertThatThrownBy(() -> offer(customers, List.of("paint"), id))
        .hasMessageContaining("there is no action \"paint\"");
    assertThatThrownBy(() -> offer(customers, List.of("count"), id))
        .hasMessageContaining("\"count\" is not for rows");
    assertThatThrownBy(() -> offer(customers, List.of(), id))
        .hasMessageContaining("there is another action \"move\"");
  }

  @Test
  void findsTheRowsOfTheTableByItself() {
    offer(of(AtTable.of(Visit.TYPE.node()), action(Level.ROW, "end")), List.of(), Map.of());
    assertThat(visits.meta("/v", ReadRules.ALL, ActionRules.ALL))
        .extracting(entry -> entry.get("name") + " " + entry.get("owner") + " " + entry.get("idMap"))
        .containsExactly("move null null", "end /t null");
  }

  /** (the visits offer the actions of a controller that is not there) */
  @Test
  void stopsTheApp() {
    new WebApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                DispatcherServletAutoConfiguration.class,
                WebMvcAutoConfiguration.class,
                AtscriptAutoConfiguration.class))
        .withBean(Database.class, () -> database)
        .withBean(JdbcClient.class, () -> Mockito.mock(JdbcClient.class))
        .withBean(VisitController.class)
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .hasMessageContaining(
                        "VisitController: @AtActionsFrom: no controller of the app is a "
                            + CustomerController.class.getName()));
  }
}
