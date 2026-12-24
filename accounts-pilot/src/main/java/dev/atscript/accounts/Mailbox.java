package dev.atscript.accounts;

import dev.atscript.auth.spring.SignInMessage;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Shows the messages instead of sending them. */
@RestController
class Mailbox {
  private final List<SignInMessage> all = new CopyOnWriteArrayList<>();

  void add(SignInMessage message) {
    all.add(message);
  }

  @GetMapping("/api/mails")
  List<SignInMessage> all() {
    return all;
  }
}
