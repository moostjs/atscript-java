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
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.AtColumn;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.JdbcDatabase;
import dev.atscript.db.RequestException;
import dev.atscript.db.Sql;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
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
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.sqlite.SQLiteDataSource;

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
      // (the last bits of the last character mean nothing: with B for A it would be the same token)
      char other = token.charAt(i) == 'A' ? 'g' : 'A';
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

  // ── In a table ────────────────────────────────────────────────────────────

  record Row(Map<String, Object> toMap) implements AtModel {}

  private static final AtType<Row> ROWS =
      new AtType<>(Row.class, Recorded.GRAPH.type("forms.as", "StateRow"), row -> new Row(map(row)));

  /** A database where something can happen between the statements of a request. */
  private static final class Slow implements Database {
    private final Database real;
    private Runnable afterRead;

    Slow(Database real) {
      this.real = real;
    }

    @Override
    public List<Object[]> select(Sql sql, List<AtColumn> columns) {
      List<Object[]> out = real.select(sql, columns);
      Runnable then = afterRead;
      afterRead = null;
      if (then != null) {
        then.run();
      }
      return out;
    }

    @Override
    public long count(Sql sql) {
      return real.count(sql);
    }

    @Override
    public long update(Sql sql) {
      return real.update(sql);
    }

    @Override
    public List<Object> insert(Sql sql) {
      return real.insert(sql);
    }

    @Override
    public <T> T transaction(Supplier<T> work) {
      return real.transaction(work);
    }

    @Override
    public String columnType(AtTable table, AtColumn column) {
      return real.columnType(table, column);
    }
  }

  private static Slow database() throws IOException {
    Path file = Files.createTempFile("states", ".db");
    file.toFile().deleteOnExit();
    Files.copy(Recorded.DIR.resolve("states.db"), file, StandardCopyOption.REPLACE_EXISTING);
    SQLiteDataSource source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + file);
    return new Slow(new JdbcDatabase(source));
  }

  @Test
  void aRequestThatIsLateDoesNotTakeWhatWasStoredSince() throws IOException {
    Slow database = database();
    HeldStates states = new HeldStates(new TableStates(ROWS, database), HOUR);
    String token = states.keep(state(), 0, null);
    // Another request takes the state and waits again under the same token, between the read and the removal
    database.afterRead =
        () -> {
          assertNotNull(states.take(token));
          states.keep(new StoredState("f", Map.of("tries", 1), List.of(1, 0), new HashMap<>()), 0, token);
        };
    assertNull(states.take(token));
    assertEquals(Map.of("tries", 1.0), plain(states.take(token).state().context()));
    assertNull(states.take(token));
  }

  @Test
  void statesThatAreOverAreRemovedFromTheTable() throws IOException {
    TableStates table = new TableStates(ROWS, database());
    HeldStates states = new HeldStates(table, HOUR);
    states.keep(state(), System.currentTimeMillis() - 60_000, null);
    states.keep(state(), -1, null);
    String good = states.keep(state(), 0, null);
    assertEquals(0, table.removeOver(Duration.ofHours(1)));
    assertEquals(1, table.removeOver(Duration.ZERO));
    assertNotNull(states.look(good));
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

  /** An invitation: the first request sends the link, and the one of the link gets a form. */
  @SuppressWarnings({"unchecked", "rawtypes"})
  private static Workflows letter(Duration good) {
    Class<Map<String, Object>> context = (Class) Map.class;
    return Workflows.builder()
        .flow("letter", Flow.of(context).step("send").step("open"))
        .step(
            "send",
            context,
            step -> {
              if (step.context().put("sent", true) != null) {
                return null;
              }
              step.expiresIn(good);
              return Pause.email("ann@example.com", "x", Map.of());
            })
        .step("open", context, step -> { step.input(Recorded.form("NameForm")); return null; })
        .build();
  }

  @Test
  void aLinkInAnEmailKeepsItsTimeWhenItIsOpened() {
    for (Duration good : List.of(Duration.ofMinutes(15), Duration.ofDays(7))) {
      HeldStates states = new HeldStates(new MemoryStates(), Duration.ofDays(1));
      List<Outlet.Mail> mails = new ArrayList<>();
      WorkflowTrigger trigger =
          WorkflowTrigger.of(letter(good)).states(states).outlet(Outlet.email(mails::add)).build();
      trigger.handle(WorkflowRequest.of(new HashMap<>(Map.of("wfid", "letter"))));
      String token = mails.get(0).token();
      String raw = token.substring("default.".length());
      long over = states.look(raw).expiresAt();
      assertTrue(Math.abs(over - System.currentTimeMillis() - good.toMillis()) < 5000);
      for (int i = 0; i < 2; i++) {
        trigger.handle(WorkflowRequest.of(sent(token, "x")));
        assertEquals(over, states.look(raw).expiresAt());
      }
    }
  }

  /** Each answer would let it wait anew. */
  @SuppressWarnings({"unchecked", "rawtypes"})
  @Test
  void aWorkflowEndsWhenAStepSaysSo() {
    Class<Map<String, Object>> context = (Class) Map.class;
    for (boolean soon : new boolean[] {true, false}) {
      Instant end = Instant.now().plus(soon ? Duration.ofMinutes(5) : Duration.ofDays(3));
      Workflows workflows =
          Workflows.builder()
              .flow("ask", Flow.of(context).step("ask"))
              .step(
                  "ask",
                  context,
                  step -> {
                    step.endsBy(end);
                    step.input(Recorded.form("NameForm"));
                    return null;
                  })
              .build();
      for (Duration kept : new Duration[] {HOUR, null}) {
        HeldStates states = new HeldStates(new MemoryStates(), kept);
        WorkflowTrigger trigger = WorkflowTrigger.of(workflows).states(states).build();
        String token =
            (String)
                map(trigger.handle(WorkflowRequest.of(new HashMap<>(Map.of("wfid", "ask")))).body())
                    .get("wfs");
        long over = states.look(token.substring("default.".length())).expiresAt();
        if (soon || kept == null) {
          assertEquals(end.toEpochMilli(), over);
        } else {
          assertTrue(Math.abs(over - System.currentTimeMillis() - kept.toMillis()) < 5000);
        }
      }
    }
  }

  @Test
  void aLinkOfTheAppWorksOnce() {
    SealedStates sealed = new SealedStates(SECRET, HOUR);
    Workflows workflows = link(step -> null);
    WorkflowTrigger only = WorkflowTrigger.of(workflows).states("sealed", sealed).build();
    assertTrue(
        assertThrows(IllegalStateException.class, () -> only.mint("link", null, null))
            .getMessage()
            .contains("again and again"));
    assertTrue(only.mint("link", null, null, "sealed").token().startsWith("sealed."));

    WorkflowTrigger both =
        WorkflowTrigger.of(workflows)
            .states("sealed", sealed)
            .states("table", new HeldStates(new MemoryStates(), HOUR))
            .build();
    String token = both.mint("link", null, null).token();
    assertTrue(token.startsWith("table."));
    both.handle(WorkflowRequest.of(sent(token, "Ann")));
    assertThrows(RequestException.class, () -> both.handle(WorkflowRequest.of(sent(token, "Ann"))));
  }

  @Test
  void whatTheAppGivesIsNotChanged() {
    WorkflowTrigger trigger =
        WorkflowTrigger.of(letter(HOUR))
            .states(new HeldStates(new MemoryStates(), HOUR))
            .outlet(Outlet.email(mail -> {}))
            .build();
    Map<String, Object> shared = new HashMap<>();
    trigger.mint("letter", shared, null);
    assertTrue(shared.isEmpty());
  }

  @Test
  void aStateIsNoOtherStepsAndNoOtherStrategys() {
    HeldStates states = new HeldStates(new MemoryStates(), HOUR);
    WorkflowTrigger before =
        WorkflowTrigger.of(link(step -> null)).states("a", states).states("b", states).build();
    String token = before.mint("link", null, null).token();
    assertEquals(
        410,
        assertThrows(
                RequestException.class,
                () -> before.handle(WorkflowRequest.of(sent("b" + token.substring(1), null))))
            .status());

    // The app is changed while the workflow waits: another step is in its place
    @SuppressWarnings({"unchecked", "rawtypes"})
    Class<Map<String, Object>> context = (Class) Map.class;
    WorkflowTrigger after =
        WorkflowTrigger.of(
                Workflows.builder()
                    .flow("link", Flow.of(context).step("do").step("ask"))
                    .step("ask", context, step -> null)
                    .step("do", context, step -> null)
                    .build())
            .states("a", states)
            .build();
    String waiting = before.mint("link", null, null).token();
    assertEquals(
        410,
        assertThrows(
                RequestException.class, () -> after.handle(WorkflowRequest.of(sent(waiting, null))))
            .status());
  }

  @Test
  void theLengthOfATokenDoesNotTellWhatIsInIt() {
    SealedStates states = new SealedStates(SECRET, HOUR);
    String known = states.keep(new StoredState("f", Map.of("user", "4711"), List.of(0), Map.of()), 0, null);
    String unknown = states.keep(new StoredState("f", Map.of(), List.of(0), Map.of()), 0, null);
    assertEquals(known.length(), unknown.length());
  }

  @Test
  void logsHaveNoTokens() {
    String token = "table.secret";
    for (Object one :
        List.of(
            new Outlet.Mail("a@b.co", "x", Map.of("code", "secret"), token),
            new WorkflowTrigger.Minted(token, 1),
            WorkflowCookie.of("session", "secret", HOUR),
            new StoredState("f", Map.of("code", "secret"), List.of(), Map.of()),
            new StateStrategy.Kept(new StoredState("f", "secret", List.of(), Map.of()), 1),
            WorkflowRequest.of(Map.of("wfs", token)))) {
      assertFalse(one.toString().contains("secret"), one.toString());
    }
  }

  @Test
  void nobodyChangesTheTypeOfAFormForOthers() {
    WorkflowTrigger trigger =
        WorkflowTrigger.of(link(step -> null))
            .states(new HeldStates(new MemoryStates(), HOUR))
            .answers(
                (answer, about) -> {
                  map(map(map(answer).get("inputRequired")).get("payload")).put("for", "ann");
                  return answer;
                })
            .build();
    assertThrows(
        UnsupportedOperationException.class,
        () -> trigger.handle(WorkflowRequest.of(new HashMap<>(Map.of("wfid", "link")))));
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
