package org.entur.ror.permission;

import java.time.Duration;

/** What every adapter shares: the default bound of a call, the usual composition, and the shape of a base URL. */
public final class BabaClients {

  /**
   * The bound of one call, the token and the body included. Baba waits for the Permission Store with three retries from
   * 1 s (4 s to 10.5 s in all) before it falls back to its own database, so a shorter bound turns a Permission Store
   * outage into {@link BabaException.Kind#TIMEOUT} for person users.
   */
  public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(12);

  private static final int ATTEMPTS = 2;
  private static final Duration CACHE_TTL = Duration.ofSeconds(10);
  private static final Duration FAILURE_TTL = Duration.ofSeconds(2);
  private static final long MAX_ENTRIES = 10_000;

  private BabaClients() {}

  /**
   * The transport, tried once more after a server error or an unreachable Baba by a {@link RetryingBabaClient} (2
   * attempts), and kept by a {@link CachingBabaClient}: answers for 10 seconds, a failure for 2, at most 10 000 entries
   * for each question.
   */
  public static BabaClient standard(BabaClient transport) {
    return new CachingBabaClient(
      new RetryingBabaClient(transport, ATTEMPTS),
      CACHE_TTL,
      FAILURE_TTL,
      MAX_ENTRIES
    );
  }

  /** The base URL without its trailing slashes, so that {@code base + "/path"} has one slash. */
  public static String withoutTrailingSlashes(String url) {
    int end = url.length();
    while (end > 0 && url.charAt(end - 1) == '/') {
      end--;
    }
    return url.substring(0, end);
  }
}
