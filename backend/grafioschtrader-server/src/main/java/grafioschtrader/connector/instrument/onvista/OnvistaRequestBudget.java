package grafioschtrader.connector.instrument.onvista;

import java.time.Duration;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;

/**
 * The one request budget of {@code api.onvista.de}, shared by the history connector and the security search. onvista
 * answers bursts with HTTP 429 and counts every request to the host, regardless of which part of GT sends it. The
 * history catch-up asks for all onvista instruments at once from a fork-join pool of several dozen threads; without a
 * common budget their requests reached onvista within milliseconds and the repetitions after the rate-limit answer
 * came back just as closely together.
 */
public final class OnvistaRequestBudget {

  /** Burst of four requests, then one request per second. */
  public static final Bandwidth BANDWIDTH = Bandwidth.builder().capacity(4).refillGreedy(4, Duration.ofSeconds(4))
      .build();

  /** The budget every production request to {@code api.onvista.de} takes a token from. */
  public static final Bucket API = Bucket.builder().addLimit(BANDWIDTH).build();

  private OnvistaRequestBudget() {
  }
}
