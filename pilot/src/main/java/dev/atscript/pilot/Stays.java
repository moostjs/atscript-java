package dev.atscript.pilot;

import dev.atscript.pilot.models.ConfirmForm;
import dev.atscript.pilot.models.GuestForm;
import dev.atscript.pilot.models.RoomForm;
import dev.atscript.workflow.Finish;
import dev.atscript.workflow.Flow;
import dev.atscript.workflow.FormInput;
import dev.atscript.workflow.Go;
import dev.atscript.workflow.Pause;
import dev.atscript.workflow.StepRun;
import dev.atscript.workflow.spring.AtFlow;
import dev.atscript.workflow.spring.AtStep;
import dev.atscript.workflow.spring.AtWorkflows;
import dev.atscript.workflow.spring.StepInput;
import java.time.Duration;
import java.util.Map;

/** A stay is asked for in steps, and booked by whoever has the email about it. */
@AtWorkflows("stays")
class Stays {
  static class Stay {
    int step;
    String name;
    String email;
    long nights;
    String room;
    boolean asked;
  }

  @AtFlow("new")
  Flow<Stay> stay() {
    return Flow.of(Stay.class).step("guest").step("room").step("mail").step("confirm");
  }

  @AtStep("guest")
  void guest(Stay stay, StepRun<Stay> run) {
    stay.step = 1;
    GuestForm form = run.input(GuestForm.class);
    if (form.name().equals("Nobody")) {
      throw run.ask(GuestForm.class).error("name", "Nobody cannot stay here");
    }
    stay.name = form.name();
    stay.email = form.email();
  }

  @AtStep("room")
  void room(Stay stay, StepRun<Stay> run) {
    stay.step = 2;
    FormInput<RoomForm> form = run.read(RoomForm.class);
    stay.nights = form.action() == null ? form.value().nights() : 1;
    stay.room = form.action() == null ? form.value().room().value() : "any";
  }

  /** (from here on the state is in the table: the link in the email works once) */
  @AtStep(value = "mail", expiresIn = "2d")
  Pause mail(Stay stay, StepRun<Stay> run) {
    if (stay.asked) {
      return null;
    }
    stay.asked = true;
    run.keepIn("table");
    return Pause.email(stay.email, "stay", Map.of("name", stay.name));
  }

  @AtStep("confirm")
  void confirm(Stay stay, @StepInput FormInput<ConfirmForm> form, StepRun<Stay> run) {
    if (form.action() != null) {
      run.finish(Finish.aborted("cancelled").message(Finish.Level.WARN, "Nothing was booked."));
      return;
    }
    run.finish(
        Finish.with(Map.of("name", stay.name, "nights", stay.nights, "room", stay.room))
            .message(Finish.Level.SUCCESS, "See you soon, " + stay.name + "!")
            .goAfter(Duration.ofSeconds(60), Go.to("/customers"), "Go now"));
  }
}
