package dev.atscript.workflow;

import static dev.atscript.workflow.Recorded.map;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtJson;
import dev.atscript.db.RequestException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** What keeps workflows that wait. */
class StatesTest {
  private static final String SECRET =
      "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f";
  private static final Duration HOUR = Duration.ofHours(1);

  private static StoredState state() {
    return new StoredState("f", Map.of("a", "é"), List.of(1, 0), new HashMap<>(Map.of("outlet", "http")));
  }

  @Test
  void readsATokenOfTheTypeScriptLibrary() {
    String token = (String) map(AtJson.parse(Recorded.read("token.json"))).get("token");
    StateStrategy.Kept kept = new SealedStates(SECRET, HOUR).look(token);
    assertEquals("f0", kept.state().flow());
    assertEquals(Map.of("a", "é"), kept.state().context());
    assertEquals(List.of(1, -3), kept.state().indexes());
    assertEquals(4102444800000L, kept.expiresAt());
  }

  @Test
  void aTokenThatWasChangedIsNone() {
    SealedStates states = new SealedStates(SECRET, HOUR);
    String token = states.keep(state(), 0, null);
    assertEquals(state(), states.look(token).state());
    assertNotEquals(token, states.keep(state(), 0, null));
    for (int i = 0; i < token.length(); i += 7) {
      char other = token.charAt(i) == 'A' ? 'B' : 'A';
      assertNull(states.look(token.substring(0, i) + other + token.substring(i + 1)));
    }
    for (String wrong : List.of("", "A", "é", token.substring(4), token + "AAAA", "=".repeat(60))) {
      assertNull(states.look(wrong));
    }
    assertNull(new SealedStates("ff".repeat(32), HOUR).look(token));
    assertThrows(IllegalArgumentException.class, () -> new SealedStates("short", HOUR));
    assertThrows(IllegalArgumentException.class, () -> new SealedStates("00".repeat(16), HOUR));
    assertThrows(IllegalArgumentException.class, () -> new SealedStates(SECRET, Duration.ZERO));
  }

  @Test
  void aStateIsOver() {
    long past = System.currentTimeMillis() - 1;
    for (StateStrategy states :
        List.of(new SealedStates(SECRET, HOUR), new HeldStates(new MemoryStates(), HOUR))) {
      assertNull(states.look(states.keep(state(), past, null)));
      assertNull(states.take(states.keep(state(), past, null)));
      assertEquals(0, states.look(states.keep(state(), -1, null)).expiresAt());
      long over = states.look(states.keep(state(), 0, null)).expiresAt() - System.currentTimeMillis();
      assertTrue(over > HOUR.toMillis() - 5000 && over <= HOUR.toMillis());
    }
  }

  @Test
  void theStoreGetsNoTokens() {
    Set<String> keys = new HashSet<>();
    StateStore store =
        new StateStore() {
          @Override
          public void put(String key, StoredState state, long expiresAt) {
            keys.add(key);
          }

          @Override
          public StateStrategy.Kept get(String key) {
            return null;
          }

          @Override
          public StateStrategy.Kept remove(String key) {
            return null;
          }
        };
    HeldStates states = new HeldStates(store, HOUR);
    String token = states.keep(state(), 0, null);
    assertEquals(22, token.length());
    assertEquals(token, states.keep(state(), 0, token));
    assertEquals(1, keys.size());
    assertTrue(keys.iterator().next().startsWith("wfh1_"));
    assertFalse(keys.iterator().next().contains(token));
  }

  // ── Links ─────────────────────────────────────────────────────────────────

  @SuppressWarnings({"unchecked", "rawtypes"})
  private static Workflows link(StepHandler<Map<String, Object>> last) {
    Class<Map<String, Object>> context = (Class) Map.class;
    return Workflows.builder()
        .flow("link", Flow.of(context).step("ask").step("do"))
        .step("ask", context, step -> { step.input(Recorded.form("NameForm")); return null; })
        .step("do", context, last)
        .build();
  }

  private static Map<String, Object> sent(String token, String name) {
    Map<String, Object> body = new HashMap<>(Map.of("wfs", token));
    if (name != null) {
      body.put("input", new HashMap<>(Map.of("formData", new HashMap<>(Map.of("name", name)))));
    }
    return body;
  }

  @Test
  void ofSeveralRequestsAtOnceOneGoesOn() throws Exception {
    AtomicInteger done = new AtomicInteger();
    WorkflowTrigger trigger =
        WorkflowTrigger.of(link(step -> { done.incrementAndGet(); return null; }))
            .states(new HeldStates(new MemoryStates(), HOUR))
            .build();
    ExecutorService threads = Executors.newFixedThreadPool(8);
    try {
      for (int round = 0; round < 50; round++) {
        String token = trigger.mint("link", null, null).token();
        done.set(0);
        List<Callable<Integer>> asks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
          asks.add(
              () -> {
                try {
                  trigger.handle(WorkflowRequest.of(sent(token, "Ann")));
                  return 201;
                } catch (RequestException e) {
                  return e.status();
                }
              });
        }
        int good = 0;
        for (Future<Integer> one : threads.invokeAll(asks)) {
          int status = one.get();
          assertTrue(status == 201 || status == 410);
          good += status == 201 ? 1 : 0;
        }
        assertEquals(1, good);
        assertEquals(1, done.get());
      }
    } finally {
      threads.shutdownNow();
    }
  }

  @Test
  void aFormThatIsAskedForAgainDoesNotMakeALinkLastLonger() {
    HeldStates states = new HeldStates(new MemoryStates(), Duration.ofDays(9));
    WorkflowTrigger trigger = WorkflowTrigger.of(link(step -> null)).states(states).build();
    WorkflowTrigger.Minted link = trigger.mint("link", Map.of("a", 1), Duration.ofMinutes(5));
    String raw = link.token().substring("default.".length());
    for (int i = 0; i < 3; i++) {
      trigger.handle(WorkflowRequest.of(sent(link.token(), i == 1 ? "x" : null)));
      assertEquals(link.expiresAt(), states.look(raw).expiresAt());
    }
    assertEquals(Map.of("a", 1.0), plain(states.look(raw).state().context()));
  }

  private static Map<String, Object> plain(Object context) {
    Map<String, Object> out = new HashMap<>(map(context));
    out.replaceAll((name, value) -> value instanceof Number number ? number.doubleValue() : value);
    return out;
  }

  @Test
  void aTokenIsGoodAgainAfterAFailureAsOftenAsIsSaid() {
    WorkflowTrigger trigger =
        WorkflowTrigger.of(link(step -> { throw new IllegalStateException("down"); }))
            .states(new HeldStates(new MemoryStates(), HOUR))
            .restoreAfter(e -> e instanceof IllegalStateException, 2)
            .build();
    String token = trigger.mint("link", null, null).token();
    for (int i = 0; i < 3; i++) {
      assertThrows(
          IllegalStateException.class, () -> trigger.handle(WorkflowRequest.of(sent(token, "Ann"))));
    }
    RequestException gone =
        assertThrows(
            RequestException.class, () -> trigger.handle(WorkflowRequest.of(sent(token, "Ann"))));
    assertEquals(410, gone.status());
  }

  @Test
  void anOutletThatFailsLeavesNothingBehind() {
    List<String> kept = new ArrayList<>();
    WorkflowTrigger trigger =
        WorkflowTrigger.of(link(step -> Pause.email("a@b.co", "x", Map.of())))
            .states(new HeldStates(new MemoryStates(), HOUR))
            .restoreAfter(e -> true, 3)
            .outlet(
                Outlet.email(
                    mail -> {
                      kept.add(mail.token());
                      throw new IllegalStateException("no server for email");
                    }))
            .build();
    String token = trigger.mint("link", null, null).token();
    assertThrows(
        IllegalStateException.class, () -> trigger.handle(WorkflowRequest.of(sent(token, "Ann"))));
    // (nobody has the new token; the old one is still good)
    assertThrows(
        RequestException.class, () -> trigger.handle(WorkflowRequest.of(sent(kept.get(0), null))));
    assertNotNull(trigger.handle(WorkflowRequest.of(sent(token, null))).body());
  }
}
