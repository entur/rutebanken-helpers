package org.entur.ror.permission;

import java.time.Duration;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * UserInfoExtractor that extracts user information from the Baba user repository, through a
 * {@link WebClientBabaClient}: the WebClient supplies the connector and the authorization. The JWT of the current
 * security context is read on the calling thread.
 * <p>
 * Calls to the API happen often in burst, for example because an application page is refreshed and multiple API calls
 * are sent at once. The answers are kept for 10 seconds, and a failure for 2 seconds. A server error or an unreachable
 * Baba is tried once more at once, without a pause. Each request to Baba waits at most 12 seconds, and a timeout is not repeated.
 * The claims of the user are never written to a log.
 */
public class RemoteBabaUserInfoExtractor extends ClientBabaUserInfoExtractor {

  /**
   * @param webClient an authorized web client that has access to the user API.
   * @param uri       the URI to the REST service.
   */
  public RemoteBabaUserInfoExtractor(WebClient webClient, String uri) {
    this(webClient, uri, BabaClients.DEFAULT_TIMEOUT);
  }

  RemoteBabaUserInfoExtractor(
    WebClient webClient,
    String uri,
    Duration timeout
  ) {
    super(
      BabaClients.standard(new WebClientBabaClient(webClient, uri, timeout))
    );
  }
}
