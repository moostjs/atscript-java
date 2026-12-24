package dev.atscript.arbac.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.atscript.arbac.Access;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Grant;
import dev.atscript.arbac.Role;
import dev.atscript.arbac.Scope;
import dev.atscript.arbac.Subject;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import dev.atscript.db.ReadRules;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import dev.atscript.db.WriteRules;
import dev.atscript.spring.AtscriptAutoConfiguration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;

/** The rows an endpoint of the application works with on behalf of a user, here agent 2. */
class OwnRowsTest {
  private static final List<Object> MINE = List.of(2L, 11L, 20L, 38L, 47L);

  private final WebApplicationContextRunner app =
      new WebApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  ArbacAutoConfiguration.class, AtscriptAutoConfiguration.class,
                  DataSourceAutoConfiguration.class,
                  DataSourceTransactionManagerAutoConfiguration.class,
                  WebMvcAutoConfiguration.class))
          .withBean(javax.sql.DataSource.class, Served::copy)
          .withBean(
              Arbac.class,
              () ->
                  new Arbac<>(
                      List.of(
                          Role.<String>named("agent")
                              .use(
                                  Access.<String>to("Ticket")
                                      .actions(
                                          user -> Scope.where(Map.of("agentId", 2)).without("spent"),
                                          "tidy")))))
          .withBean(
              CurrentSubject.class,
              () -> () -> new Subject<String>("u", List.of("agent"), () -> "someone"));

  private interface Work {
    void on(Rows<Served.Any> mine, Rows<Served.Any> all);
  }

  private void with(Work work) {
    app.run(
        context -> {
          assertThat(context).hasNotFailed();
          CurrentAccess<?> access = context.getBean(CurrentAccess.class);
          Rows<Served.Any> all =
              Rows.of(Served.type("views.as#Ticket"), context.getBean(Database.class));
          Grant grant = access.require("Ticket", "tidy");
          work.on(access.rows(all, grant), all);
        });
  }

  private static List<Object> ids(List<Served.Any> rows) {
    return rows.stream().map(row -> row.toMap().get("id")).toList();
  }

  private static void assertRefused(int status, org.assertj.core.api.ThrowableAssert.ThrowingCallable write) {
    assertThatThrownBy(write)
        .isInstanceOfSatisfying(
            RequestException.class, e -> assertThat(e.status()).isEqualTo(status));
  }

  @Test
  void thereAreNoOthers() {
    with(
        (mine, all) -> {
          assertThat(ids(mine.find(Map.of(), Take.ALL.by("id")))).isEqualTo(MINE);
          assertThat(mine.find(Map.of("$or", List.of(Map.of("id", 2), Map.of("id", 3))))).hasSize(1);
          assertThat(mine.first(Map.of("id", 3))).isEmpty();
          assertThat(mine.count(Map.of())).isEqualTo(5);
          // (the application itself may name any field)
          assertThat(mine.count(Map.of("spent", Map.of("$gt", 9)))).isEqualTo(2);
          assertThat(mine.first(Map.of("id", 2)).orElseThrow().toMap()).containsKey("spent");
        });
  }

  @Test
  void manyAreChangedOnlyWithinThem() {
    with(
        (mine, all) -> {
          long others = all.count(Map.of("title", "tidied"));
          assertThat(mine.updateMany(Map.of(), Map.of("title", "tidied")).matched()).isEqualTo(5);
          assertThat(ids(all.find(Map.of("title", "tidied"), Take.ALL.by("id")))).isEqualTo(MINE);
          assertThat(others).isZero();
          assertThat(
                  mine.updateMany(
                          Map.of("title", "tidied"), Map.of("estimate", Map.of("$inc", 1)),
                          Take.first(2).by("id"))
                      .matched())
              .isEqualTo(2);
          assertThat(mine.updateMany(Map.of("id", 3), Map.of("title", "x")).matched()).isZero();
          // (nor out of them)
          assertRefused(403, () -> mine.updateMany(Map.of(), Map.of("agentId", 3)));
          assertThat(mine.count(Map.of())).isEqualTo(5);
          assertRefused(400, () -> mine.updateMany(Map.of(), Map.of("id", 3)));
          assertRefused(400, () -> mine.updateMany(Map.of("nothing", 1), Map.of("title", "x")));
        });
  }

  @Test
  void oneIsWrittenOnlyWithinThem() {
    with(
        (mine, all) -> {
          assertThat(mine.update(Map.of("id", 2, "title", "new")).matched()).isEqualTo(1);
          assertRefused(404, () -> mine.update(Map.of("id", 3, "title", "new")));
          assertRefused(404, () -> mine.update(Map.of("id", 999, "title", "new")));
          assertRefused(403, () -> mine.update(Map.of("id", 2, "agentId", 3)));
          Map<String, Object> row =
              Map.of("title", "n", "estimate", 1, "detail", Map.of(), "items", List.of());
          assertRefused(403, () -> mine.insert(with(row, "N-1", 3)));
          assertThat(all.count(Map.of("code", "N-1"))).isZero();
          assertThat(mine.insert(with(row, "N-2", 2))).isNotNull();
          assertRefused(
              403, () -> mine.insertMany(List.of(with(row, "N-3", 2), with(row, "N-4", 3))));
          assertThat(all.count(Map.of("code", "N-3"))).isZero();
        });
  }

  private static Map<String, Object> with(Map<String, Object> row, String code, int agent) {
    Map<String, Object> out = new java.util.HashMap<>(row);
    out.put("code", code);
    out.put("agentId", agent);
    return out;
  }

  @Test
  void onlyTheyAreRemoved() {
    with(
        (mine, all) -> {
          long before = all.count(Map.of());
          assertThat(mine.removeMany(Map.of("id", 3))).isZero();
          assertThat(mine.removeMany(Map.of(), Take.first(2).by("id"))).isEqualTo(2);
          assertThat(mine.removeMany(Map.of())).isEqualTo(3);
          assertThat(all.count(Map.of())).isEqualTo(before - 5);
          assertThatThrownBy(() -> mine.touch(List.of(Map.of("id", 3, "version", 1))))
              .isInstanceOf(UnsupportedOperationException.class);
          assertThatThrownBy(() -> mine.within(null, WriteRules.ALL, ReadRules.ALL))
              .isInstanceOf(IllegalStateException.class);
        });
  }

  @Test
  void relatedRowsAreLoadedWhenAsked() {
    with(
        (mine, all) -> {
          assertThat(mine.first(Map.of("id", 2)).orElseThrow().toMap()).doesNotContainKey("agent");
          for (Served.Any row : all.find(Map.of("agentId", 2), Take.ALL.with("agent"))) {
            assertThat(Served.object(row.toMap().get("agent"))).containsEntry("id", 2L);
          }
          // (who may not read agents has none; NoWayAroundTest has some who may read a few)
          for (Served.Any row : mine.find(Map.of(), Take.ALL.with("agent"))) {
            assertThat(row.toMap()).containsEntry("agent", null);
          }
          assertRefused(400, () -> mine.find(Map.of(), Take.ALL.with("nothing")));
          assertThatThrownBy(() -> mine.removeMany(Map.of(), Take.first(1).with("agent")))
              .isInstanceOf(IllegalArgumentException.class);
        });
  }

  /** A series has no rows to change: on every database as on MongoDB, which cannot do more. */
  @Test
  void rowsOfASeriesAreInsertedAndRemovedOnly() {
    app.run(
        context -> {
          Database database = context.getBean(Database.class);
          Rows<Served.Any> series = Rows.of(Served.type("series.as#Reading"), database);
          Map<String, Object> row = Map.of("at", 5L, "meterId", 1, "kind", "own", "value", 1);
          series.insert(row);
          series.insertMany(List.of(row, row));
          Map<String, Object> own = Map.of("kind", "own");
          assertInsertOnly(() -> series.updateMany(own, Map.of("value", 2)));
          assertInsertOnly(() -> series.update(Map.of("at", 5L, "value", 2)));
          assertInsertOnly(() -> database.transaction(() -> series.insert(row)));
          assertInsertOnly(() -> database.transaction(() -> series.removeMany(own)));
          assertThat(series.find(own))
              .hasSize(3)
              .allSatisfy(one -> assertThat(one.toMap().get("value")).isEqualTo(1L));
          assertThat(series.removeMany(own)).isEqualTo(3);
        });
  }

  private static void assertInsertOnly(org.assertj.core.api.ThrowableAssert.ThrowingCallable work) {
    assertThatThrownBy(work)
        .isInstanceOfSatisfying(
            RequestException.class,
            e -> {
              assertThat(e.status()).isEqualTo(400);
              assertThat(e.body()).containsEntry("code", "INSERT_ONLY");
            });
  }
}
