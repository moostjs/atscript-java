package dev.atscript.pilot;

import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import dev.atscript.mcp.spring.AtTool;
import dev.atscript.mcp.spring.ToolException;
import dev.atscript.pilot.models.BookVisit;
import dev.atscript.pilot.models.BookedVisit;
import dev.atscript.pilot.models.Customer;
import dev.atscript.pilot.models.FindCustomers;
import dev.atscript.pilot.models.FoundCustomers;
import dev.atscript.pilot.models.Visit;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** What an assistant can do for the house, at /mcp. */
@Component
class CustomerTools {
  private final Rows<Customer> customers;
  private final Rows<Visit> visits;

  CustomerTools(Database database) {
    this.customers = Rows.of(Customer.TYPE, database);
    this.visits = Rows.of(Visit.TYPE, database);
  }

  @AtTool(value = "find_customers", readOnly = true)
  FoundCustomers find(FindCustomers input) {
    Map<String, Object> asked = new LinkedHashMap<>();
    asked.put("address.country", input.country());
    if (input.level() != null) {
      asked.put("level", input.level());
    }
    long limit = input.limit() == null ? 10 : input.limit();
    return new FoundCustomers(
        customers.find(asked, Take.first(limit).byDescending("spent")), customers.count(asked));
  }

  @AtTool(value = "book_visit", destructive = false)
  BookedVisit book(BookVisit input) {
    if (customers.count(Map.of("id", input.customerId())) == 0) {
      throw new ToolException(
          "NO_CUSTOMER", "There is no customer with this number", Map.of("customerId", input.customerId()));
    }
    Object id =
        visits.insert(
            Map.of(
                "customerId", input.customerId(),
                "room", input.room(),
                "from", input.from(),
                "hours", input.hours()));
    return new BookedVisit(((Number) id).longValue());
  }
}
