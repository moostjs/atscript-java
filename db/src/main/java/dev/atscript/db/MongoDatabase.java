package dev.atscript.db;

import com.mongodb.MongoException;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import java.util.List;
import java.util.Set;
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

  private final MongoClient client;
  private final String name;
  private final FieldCipher cipher;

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

  MongoCollection<Document> collection(AtTable table) {
    return client.getDatabase(name).getCollection(table.name());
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

  @Override
  public <T> T transaction(Supplier<T> work) {
    if (open.get() != null) {
      return work.get();
    }
    try (ClientSession session = client.startSession()) {
      session.startTransaction();
      open.set(session);
      try {
        T out = work.get();
        session.commitTransaction();
        return out;
      } finally {
        open.remove();
        if (session.hasActiveTransaction()) {
          session.abortTransaction();
        }
      }
    }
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
