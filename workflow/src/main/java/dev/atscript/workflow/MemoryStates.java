package dev.atscript.workflow;

import dev.atscript.AtJson;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Keeps states in memory, for tests: they are gone when the app stops, and other servers have none. */
public final class MemoryStates implements StateStore {
  private record Entry(String state, long expiresAt) {}

  private final Map<String, Entry> all = new ConcurrentHashMap<>();

  @Override
  public void put(String key, StoredState state, long expiresAt) {
    long now = System.currentTimeMillis();
    for (Iterator<Entry> old = all.values().iterator(); old.hasNext(); ) {
      long over = old.next().expiresAt;
      if (over > 0 && over < now) {
        old.remove();
      }
    }
    all.put(key, new Entry(AtJson.write(state.toMap()), expiresAt));
  }

  @Override
  public StateStrategy.Kept get(String key) {
    return kept(all.get(key));
  }

  @Override
  public StateStrategy.Kept remove(String key) {
    return kept(all.remove(key));
  }

  private static StateStrategy.Kept kept(Entry entry) {
    return entry == null
        ? null
        : new StateStrategy.Kept(StoredState.of(AtJson.parse(entry.state)), entry.expiresAt);
  }
}
