package dev.atscript.db;

import com.mongodb.MongoCommandException;
import com.mongodb.MongoException;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bson.Document;

/**
 * A database of MongoDB. Its tables are collections: nothing is asked of it in SQL.
 */
public final class MongoDatabase implements Database {
  /** A pattern the server cannot read. */
  private static final Set<Integer> BAD_REGEX = Set.of(51091, 51108, 51109, 51111);

  private static final Set<Integer> BAD_SELECT = Set.of(31249, 31254);
  private static final int UNKNOWN_ZONE = 40485;
  private static final Pattern ZONE =
      Pattern.compile("time zone identifier:\\s*\"([^\"]*)\"");
  private static final int BAD_VALUE = 2;
  private static final int IS_THERE = 48;
  private static final System.Logger LOG = System.getLogger(MongoDatabase.class.getName());

  /** The server has no Atlas Search. */
  private static final Set<Integer> NO_SEARCH = Set.of(31082, 6047401);

  /** Another transaction changes the same document. */
  private static final int WRITE_CONFLICT = 112;

  private final MongoClient client;
  private final String name;
  private final FieldCipher cipher;

  /** The time series that were found, or made. */
  private final Set<String> series = ConcurrentHashMap.newKeySet();

  /** Whether the server has transactions; null as long as it was not asked. */
  private volatile Boolean transactions;

  /** The session of the transaction this thread is in. */
  private final ThreadLocal<ClientSession> open = new ThreadLocal<>();

  public MongoDatabase(MongoClient client, String name) {
    this(client, name, null);
  }

  /** @param cipher for tables with {@code @db.encrypted} fields; may be null */
  public MongoDatabase(MongoClient client, String name, FieldCipher cipher) {
    this.client = client;
    this.name = name;
    this.cipher = cipher;
  }

  @Override
  public FieldCipher cipher() {
    return cipher;
  }

  /** @param write whether rows are to be stored, for which the collection has to be there */
  MongoCollection<Document> collection(AtTable table, boolean write) {
    if (table.series() != null && !series.contains(table.name()) && holds(table, write)) {
      series.add(table.name());
    }
    return collection(table.name());
  }

  /**
   * Whether the time series of a table is there. The first row stored would make an ordinary
   * collection, in which a time finds nothing: it is made here. Anything else by that name is refused.
   */
  private boolean holds(AtTable table, boolean write) {
    Document live = live(table.name());
    if (live == null && write) {
      if (live(table.name() + "__recreate") != null) {
        throw new IllegalStateException(
            "Time series \"" + table.name() + "\" is being recreated: its rows are in \"" + table.name()
                + "__recreate\" until schema sync has finished");
      }
      Document create = new Document("create", table.name());
      table.series().forEach((name, value) -> create.append(name, MongoValues.plain(value)));
      try {
        client.getDatabase(name).runCommand(create);
      } catch (MongoCommandException e) {
        // (another server may just have made it)
        if (e.getErrorCode() != IS_THERE) {
          throw e;
        }
      }
      live = live(table.name());
    }
    if (live == null) {
      return false;
    }
    Document options = live.get("options", new Document()).get("timeseries", new Document());
    Map<String, Object> wanted = Values.object(table.series().get("timeseries"));
    if (!Objects.equals(options.get("timeField"), wanted.get("timeField"))
        || !Objects.equals(options.get("metaField"), wanted.get("metaField"))) {
      LOG.log(
          System.Logger.Level.ERROR,
          "Collection \"" + table.name() + "\" is not the time series of its model: run schema sync");
      throw RequestException.schemaMismatch();
    }
    return true;
  }

  private Document live(String collection) {
    return client
        .getDatabase(name)
        .listCollections()
        .filter(new Document("name", collection))
        .first();
  }

  MongoCollection<Document> collection(String collection) {
    return client.getDatabase(name).getCollection(collection);
  }

  /** The session to read and write in, or null outside of a transaction. */
  ClientSession session() {
    return open.get();
  }

  /** Runs what asks the server something; what it refuses of a request is told the client. */
  <T> T ask(Supplier<T> work) {
    try {
      return work.get();
    } catch (MongoException e) {
      throw refused(e);
    }
  }

  private static RuntimeException refused(MongoException e) {
    String message = String.valueOf(e.getMessage());
    int code = e.getCode();
    if (BAD_REGEX.contains(code) || code == BAD_VALUE && message.contains("Regular expression")) {
      return RequestException.invalidQuery("", "Invalid pattern ($regex): " + reason(message));
    }
    if (BAD_SELECT.contains(code)) {
      return RequestException.invalidQuery("$select", own(message));
    }
    if (NO_SEARCH.contains(code)) {
      return RequestException.badRequest(
          "",
          "Text and vector search need Atlas Search, which this MongoDB server does not have",
          "NOT_SUPPORTED",
          null);
    }
    if (code == UNKNOWN_ZONE) {
      Matcher zone = ZONE.matcher(message);
      return RequestException.unavailable(
          "$select",
          zone.find()
              ? "MongoDB does not recognize time zone \"" + zone.group(1)
                  + "\" — its time zone database may be outdated"
              : "MongoDB does not recognize a bucket time zone: " + reason(message),
          "BUCKET_TZ_UNAVAILABLE");
    }
    return e;
  }

  private static String own(String message) {
    return message.replaceFirst("^[^']*'?.*?\\(.*?\\): '(.*)' on server .*$", "$1");
  }

  /** (the driver adds where it was, the server where it met it) */
  private static String reason(String message) {
    String own = own(message);
    int cause = own.lastIndexOf(" :: caused by :: ");
    return cause < 0 ? own : own.substring(cause + " :: caused by :: ".length()).strip();
  }

  /**
   * {@inheritDoc}
   *
   * <p>Where another transaction is in its way, {@code work} runs again from the start: it may only
   * change what the database takes back. When that goes on for two minutes, the client is told to try
   * later (503). On a server without transactions, one that is no replica set, {@code work} just runs.
   */
  @Override
  public <T> T transaction(Supplier<T> work) {
    if (open.get() != null) {
      return work.get();
    }
    if (!transactions()) {
      return work.get();
    }
    try (ClientSession session = client.startSession()) {
      return session.withTransaction(
          () -> {
            open.set(session);
            try {
              return work.get();
            } finally {
              open.remove();
            }
          });
    } catch (MongoException e) {
      throw e.getCode() == WRITE_CONFLICT
              || e.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)
              || e.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)
          ? RequestException.busy("SERIALIZATION_FAILURE", own(String.valueOf(e.getMessage())))
          : e;
    }
  }

  @Override
  public boolean inTransaction() {
    return open.get() != null;
  }

  @Override
  public boolean undoes() {
    return transactions();
  }

  /** Whether the server has transactions: one that stands alone has none. */
  private boolean transactions() {
    Boolean known = transactions;
    if (known == null) {
      Document server = client.getDatabase("admin").runCommand(new Document("hello", 1));
      known =
          server.get("setName") != null
              || Boolean.TRUE.equals(server.get("isreplicaset"))
              || "isdbgrid".equals(server.get("msg"));
      transactions = known;
    }
    return known;
  }

  // ── SQL ───────────────────────────────────────────────────────────────────

  private static UnsupportedOperationException none() {
    return new UnsupportedOperationException("MongoDB takes no SQL");
  }

  @Override
  public List<Object[]> select(Sql sql, List<AtColumn> columns) {
    throw none();
  }

  @Override
  public long count(Sql sql) {
    throw none();
  }

  @Override
  public long update(Sql sql) {
    throw none();
  }

  @Override
  public String columnType(AtTable table, AtColumn column) {
    throw none();
  }
}
