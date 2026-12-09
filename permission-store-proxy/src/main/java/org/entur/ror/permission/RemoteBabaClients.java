package org.entur.ror.permission;

import java.time.Duration;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * The {@link BabaClient} that the {@code Remote*} extractors ask: a {@link WebClientBabaClient}, repeated once by a
 * {@link RetryingBabaClient}, and kept by a {@link CachingBabaClient}. Both extractors take it from here, so that they
 * keep the same answers, failures and bounds.
 */
final class RemoteBabaClients {

  /** The bound of one call, the token and the body included. */
  static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(12);

  private static final int ATTEMPTS = 2;
  private static final Duration CACHE_TTL = Duration.ofSeconds(10);
  private static final Duration FAILURE_TTL = Duration.ofSeconds(2);
  private static final long MAX_ENTRIES = 10_000;

  private RemoteBabaClients() {}

  static BabaClient create(WebClient webClient, String uri, Duration timeout) {
    return new CachingBabaClient(
      new RetryingBabaClient(
        new WebClientBabaClient(webClient, uri, timeout),
        ATTEMPTS
      ),
      CACHE_TTL,
      FAILURE_TTL,
      MAX_ENTRIES
    );
  }
}
