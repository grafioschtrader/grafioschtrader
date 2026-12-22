package grafiosch.webpush;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;

/**
 * Request budgets per user for the two push operations that do not use the daily budget: the confirmation after a
 * sign-in, 30 per hour, because the session of the mobile application ends with every close; and the test notification,
 * 5 per 10 minutes, because each one is a request to a foreign push service. The buckets live in memory and are
 * forgotten after their period of inactivity.
 */
@Component
public class WebPushRequestLimiter {
  private static final int CAPACITY = 100_000;

  /** The two budgets. */
  public enum Purpose {
    CONFIRM(30, Duration.ofHours(1)), TEST(5, Duration.ofMinutes(10));

    private final int requests;
    private final Duration period;

    Purpose(int requests, Duration period) {
      this.requests = requests;
      this.period = period;
    }
  }

  private record Key(Purpose purpose, Integer idUser) {
  }

  private record Entry(Bucket bucket, long lastSeen) {
  }

  private final Map<Key, Entry> entries = new HashMap<>();

  /**
   * Takes one request from the budget of the user.
   *
   * @return false when the budget is spent
   */
  public synchronized boolean tryConsume(Purpose purpose, Integer idUser) {
    long now = System.nanoTime();
    entries.entrySet().removeIf(e -> now - e.getValue().lastSeen() >= e.getKey().purpose().period.toNanos());
    Key key = new Key(purpose, idUser);
    Entry entry = entries.get(key);
    if (entry == null) {
      if (entries.size() >= CAPACITY) {
        return false;
      }
      entry = new Entry(Bucket.builder()
          .addLimit(
              Bandwidth.builder().capacity(purpose.requests).refillGreedy(purpose.requests, purpose.period).build())
          .build(), now);
    }
    entries.put(key, new Entry(entry.bucket(), now));
    return entry.bucket().tryConsume(1);
  }
}
