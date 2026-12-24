package dev.atscript.auth;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Keeps sessions in the memory of this server: for tests, and for an app that may sign everyone out. */
public final class MemorySessions implements SessionStore {
  private final Map<String, Credential> all = new ConcurrentHashMap<>();
  private final Clock clock;

  /** How many there may be before those that are over are looked for. */
  private final AtomicLong sweep = new AtomicLong(1024);

  public MemorySessions() {
    this(Clock.systemUTC());
  }

  public MemorySessions(Clock clock) {
    this.clock = clock;
  }

  private boolean live(Credential one) {
    return one.expiresAt() > clock.millis();
  }

  @Override
  public void put(String key, Credential credential) {
    long limit = sweep.get();
    if (all.size() >= limit && sweep.compareAndSet(limit, Long.MAX_VALUE)) {
      all.values().removeIf(one -> !live(one));
      sweep.set(Math.max(1024, all.size() * 2L));
    }
    all.put(key, credential);
  }

  @Override
  public Credential get(String key) {
    Credential out = all.get(key);
    return out != null && live(out) ? out : null;
  }

  @Override
  public boolean rotate(String key, Credential credential) {
    boolean[] done = {false};
    all.computeIfPresent(
        key,
        (same, now) -> {
          done[0] = now.rotatedAt() == 0;
          return done[0] ? credential : now;
        });
    return done[0];
  }

  @Override
  public void touch(String key, long at) {
    all.computeIfPresent(key, (same, now) -> now.seen(at));
  }

  @Override
  public void remove(String key) {
    all.remove(key);
  }

  @Override
  public void removeAll(String userId) {
    all.values().removeIf(one -> one.userId().equals(userId));
  }

  @Override
  public List<Kept> of(String userId) {
    return all.entrySet().stream()
        .filter(one -> one.getValue().userId().equals(userId) && live(one.getValue()))
        .map(one -> new Kept(one.getKey(), one.getValue()))
        .toList();
  }
}
