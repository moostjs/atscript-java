package dev.atscript.auth.spring;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class MemoryCountersTest {
  /** (one connection has all addresses of a /64) */
  @Test
  void manyAddressesOfOneClientAreOne() {
    assertThat(SignInCodes.network("2001:db8:1:2::1"))
        .isEqualTo(SignInCodes.network("2001:DB8:1:2:ffff:0:0:9%en0"))
        .isNotEqualTo(SignInCodes.network("2001:db8:1:3::1"));
    assertThat(SignInCodes.network("::ffff:203.0.113.9")).isEqualTo("203.0.113.9");
    for (String as : List.of("203.0.113.9", "", "unknown", "a:b")) {
      assertThat(SignInCodes.network(as)).isEqualTo(as);
    }
  }

  private long now = 1000;

  private final Clock clock =
      new Clock() {
        @Override
        public ZoneId getZone() {
          return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
          return this;
        }

        @Override
        public Instant instant() {
          return Instant.ofEpochMilli(now);
        }
      };

  @Test
  void theTimeStartsWithTheFirstOne() {
    MemoryCounters counters = new MemoryCounters(clock, 100);
    Duration second = Duration.ofSeconds(1);
    assertThat(counters.hit("a", second)).isEqualTo(1);
    now += 999;
    assertThat(counters.hit("a", second)).isEqualTo(2);
    assertThat(counters.count("a")).isEqualTo(2);
    now += 1;
    assertThat(counters.count("a")).isZero();
    assertThat(counters.hit("a", second)).isEqualTo(1);
    counters.keep("a", Duration.ofSeconds(5));
    now += 4000;
    assertThat(counters.count("a")).isEqualTo(1);
    counters.reset("a");
    assertThat(counters.count("a")).isZero();
    counters.keep("a", second);
    assertThat(counters.count("a")).isZero();
  }

  /** Who tries many names does not make the others forgotten. */
  @Test
  void triedNamesGoFirst() {
    MemoryCounters counters = new MemoryCounters(clock, 2000);
    for (int i = 0; i < 1500; i++) {
      counters.hit("code-wrong:" + i, Duration.ofHours(1));
    }
    for (int i = 0; i < 10_000; i++) {
      counters.hit(MemoryCounters.CHEAP + i, Duration.ofHours(1));
    }
    for (int i = 0; i < 1500; i++) {
      assertThat(counters.count("code-wrong:" + i)).isEqualTo(1);
    }
    assertThat(counters.count(MemoryCounters.CHEAP + 9_999)).isEqualTo(1);
    assertThat(counters.count(MemoryCounters.CHEAP + 1)).isZero();
    assertThat(counters.size()).isLessThanOrEqualTo(2000);
    now += Duration.ofHours(2).toMillis();
    for (int i = 0; i < 3000; i++) {
      counters.hit("other:" + i, Duration.ofHours(1));
    }
    assertThat(counters.size()).isLessThanOrEqualTo(2000);
    assertThat(counters.count("other:2999")).isEqualTo(1);
  }
}
