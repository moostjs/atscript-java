package dev.atscript.workflow.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.core.annotation.AliasFor;
import org.springframework.stereotype.Component;

/**
 * A class with workflows and the steps they have:
 *
 * <pre>{@code
 * @AtWorkflows("users")
 * class Invitations {
 *   static class Invite {
 *     String email;
 *     boolean sent;
 *   }
 *
 *   @AtFlow("invite")
 *   Flow<Invite> invite() {
 *     return Flow.of(Invite.class).step("ask").step("send").step("accept");
 *   }
 *
 *   @AtStep("ask")
 *   void ask(Invite invite, @StepInput InviteForm form) {
 *     invite.email = form.email();
 *   }
 *
 *   @AtStep(value = "send", expiresIn = "7d")
 *   Pause send(Invite invite) {
 *     if (invite.sent) {
 *       return null;
 *     }
 *     invite.sent = true;
 *     return Pause.email(invite.email, "invite", Map.of());
 *   }
 *
 *   @AtStep("accept")
 *   void accept(Invite invite, @StepInput AcceptForm form, StepRun<Invite> step) { … }
 * }
 * }</pre>
 *
 * An {@link AtWorkflowController} offers them to clients.
 */
@Documented
@Component
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface AtWorkflows {
  /**
   * What the ids of the workflows and the names of the steps begin with: {@code users/invite}. Workflows
   * name their steps without it, and those of other classes from the root: {@code /auth/code}.
   */
  @AliasFor("prefix")
  String value() default "";

  /** The same as {@link #value}. */
  @AliasFor("value")
  String prefix() default "";
}
