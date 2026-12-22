package dev.atscript.pilot;

import dev.atscript.db.Database;
import dev.atscript.pilot.models.Customer;
import dev.atscript.spring.AtTableController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/customers")
class CustomerController extends AtTableController<Customer> {
  CustomerController(Database database) {
    super(Customer.TYPE, database);
  }
}
