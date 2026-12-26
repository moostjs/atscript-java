package dev.atscript.astest;

import dev.atscript.db.Database;
import dev.atscript.db.Sql;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

/**
 * SQL Server finds new rows some seconds after they are written. Here a search waits for the index,
 * as it does in the TypeScript server of these tests; the library never waits. Not inside of a
 * transaction, whose own rows count as missing until it ends.
 */
@Component
final class SettledSearch implements BeanPostProcessor {
  /** The indexes of the tables a statement names that lack rows. */
  private static final String MISSING =
      "SELECT COUNT(*) FROM sys.fulltext_indexes"
          + " WHERE CHARINDEX('\"' + OBJECT_NAME(object_id) + '\"', ?) > 0"
          + " AND (OBJECTPROPERTYEX(object_id, 'TableFulltextPendingChanges') > 0"
          + " OR OBJECTPROPERTYEX(object_id, 'TableFulltextPopulateStatus') NOT IN (0, 4))";

  @Override
  public Object postProcessAfterInitialization(Object bean, String name) {
    if (!(bean instanceof Database database)) {
      return bean;
    }
    return Proxy.newProxyInstance(
        getClass().getClassLoader(),
        new Class<?>[] {Database.class},
        (proxy, method, args) -> {
          if (args != null && args[0] instanceof Sql sql && sql.text().contains("CONTAINS")
              && !database.inTransaction()) {
            settle(database, sql.text());
          }
          try {
            return method.invoke(database, args);
          } catch (InvocationTargetException e) {
            throw e.getCause();
          }
        });
  }

  private static void settle(Database database, String search) throws InterruptedException {
    long end = System.currentTimeMillis() + 60_000;
    Sql missing = new Sql(MISSING, List.of(search));
    while (database.count(missing) > 0) {
      if (System.currentTimeMillis() > end) {
        throw new IllegalStateException("The full-text index did not catch up");
      }
      Thread.sleep(100);
    }
  }
}
