package dev.atscript.auth.spring;

import java.time.Clock;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** The {@link Counters} of one server. */
final class MemoryCounters implements Counters {
  /** Anyone can make as many of these as they like, by trying names: they go first. */
  static final String CHEAP = "tried:";

  private static final int SWEEP = 1024;

  private static final class Entry {
    long count;
    long until;
  }

  private final Clock clock;
  private final int most;

  // (by age, so that the oldest go first)
  private final Map<String, Entry> cheap = new LinkedHashMap<>();
  private final Map<String, Entry> others = new LinkedHashMap<>();
  private int sweepAt = SWEEP;

  MemoryCounters(Clock clock, int most) {
    this.clock = clock;
    this.most = most;
  }

  private Map<String, Entry> map(String key) {
    return key.startsWith(CHEAP) ? cheap : others;
  }

  @Override
  public synchronized long hit(String key, Duration time) {
    long now = clock.millis();
    Map<String, Entry> map = map(key);
    Entry entry = map.get(key);
    if (entry != null && entry.until > now) {
      return ++entry.count;
    }
    map.remove(key);
    makeRoom(now);
    entry = new Entry();
    entry.count = 1;
    entry.until = now + time.toMillis();
    map.put(key, entry);
    return 1;
  }

  synchronized int size() {
    return cheap.size() + others.size();
  }

  private void makeRoom(long now) {
    if (size() < sweepAt) {
      return;
    }
    cheap.values().removeIf(entry -> entry.until <= now);
    others.values().removeIf(entry -> entry.until <= now);
    // (at the limit several go at once: looking through all for each new one would be slow)
    for (int left = size() < most ? 0 : Math.max(1, most / 16); left > 0; left--) {
      Iterator<?> oldest = (cheap.isEmpty() ? others : cheap).values().iterator();
      oldest.next();
      oldest.remove();
    }
    sweepAt = Math.min(most, Math.max(SWEEP, size() * 2));
  }

  @Override
  public synchronized long count(String key) {
    Entry entry = map(key).get(key);
    return entry != null && entry.until > clock.millis() ? entry.count : 0;
  }

  @Override
  public synchronized void keep(String key, Duration time) {
    Map<String, Entry> map = map(key);
    long now = clock.millis();
    Entry entry = map.get(key);
    if (entry != null && entry.until > now) {
      entry.until = now + time.toMillis();
      map.remove(key);
      map.put(key, entry);
    }
  }

  @Override
  public synchronized void reset(String key) {
    map(key).remove(key);
  }
}
