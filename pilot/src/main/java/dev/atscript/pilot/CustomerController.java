package dev.atscript.pilot;

import dev.atscript.db.ActionRow;
import dev.atscript.db.ActionTarget;
import dev.atscript.db.Database;
import dev.atscript.db.TableAction.Level;
import dev.atscript.pilot.models.Customer;
import dev.atscript.pilot.models.CustomerNote;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.ActionInput;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtClientAction;
import dev.atscript.spring.AtRefusal;
import dev.atscript.spring.AtTableController;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Primary
@RestController
@RequestMapping("/api/customers")
@AtClientAction(value = "open", label = "Open", level = Level.ROW, navigate = "/customers/$1")
class CustomerController extends AtTableController<Customer> {
  private final JdbcClient jdbc;

  CustomerController(Database database, JdbcClient jdbc) {
    super(Customer.TYPE, database);
    this.jdbc = jdbc;
  }

  @PostMapping("/actions/promote")
  @AtAction(
      value = "promote",
      label = "Make gold",
      intent = "positive",
      fields = "level",
      prompt = "Make customer $1 gold?")
  void promote(@ActionId long id) {
    jdbc.sql("UPDATE customers SET level = 'gold' WHERE id = ?").param(id).update();
  }

  @AtRefusal("promote")
  String promoted(ActionRow customer) {
    return "gold".equals(customer.string("level")) ? "Is gold already" : null;
  }

  @PostMapping("/actions/note")
  @AtAction(value = "note", label = "Add a note")
  void note(@ActionId long id, @ActionInput CustomerNote note) {
    jdbc.sql("UPDATE customers SET note = ? WHERE id = ?").params(note.text(), id).update();
  }

  @PostMapping("/actions/unsubscribe")
  @AtAction(
      value = "unsubscribe",
      label = "Unsubscribe",
      fields = "newsletter",
      prompt = {"Stop the newsletter of customer $1?", "Stop the newsletter of $N customers?"},
      queryTarget = true)
  Map<String, Object> unsubscribe(ActionTarget customers) {
    for (List<ActionRow> batch : customers.batches()) {
      jdbc.sql("UPDATE customers SET newsletter = false WHERE id IN (:ids)")
          .param("ids", batch.stream().map(customer -> customer.integer("id")).toList())
          .update();
    }
    return customers.summary();
  }

  @AtRefusal("unsubscribe")
  String unsubscribed(ActionRow customer) {
    return customer.bool("newsletter") ? null : "Gets no newsletter";
  }
}
