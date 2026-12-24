package dev.atscript.pilot;

import dev.atscript.db.Database;
import dev.atscript.pilot.models.WorkflowState;
import dev.atscript.workflow.HeldStates;
import dev.atscript.workflow.Outlet;
import dev.atscript.workflow.StateStrategy;
import dev.atscript.workflow.TableStates;
import dev.atscript.workflow.spring.AtWorkflowController;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workflows")
class WorkflowsController extends AtWorkflowController {
  private final Mailbox mailbox;

  WorkflowsController(Mailbox mailbox) {
    super("stays/new");
    this.mailbox = mailbox;
  }

  /** (the pilot sends no emails: the browser test reads them here) */
  @GetMapping("/mails")
  List<Outlet.Mail> mails() {
    return mailbox.mails;
  }

  static class Mailbox {
    final List<Outlet.Mail> mails = new CopyOnWriteArrayList<>();
  }

  @Configuration
  static class States {
    @Bean
    Mailbox mailbox() {
      return new Mailbox();
    }

    @Bean
    Outlet mail(Mailbox mailbox) {
      return Outlet.email(mailbox.mails::add);
    }

    @Bean
    StateStrategy table(Database database) {
      return new HeldStates(new TableStates(WorkflowState.TYPE, database), Duration.ofDays(1));
    }
  }
}
