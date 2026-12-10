package org.entur.ror.permission;

import java.time.Duration;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Role assignment extractor that retrieves role assignments from the API exposed by the organisation repository Baba,
 * through a {@link WebClientBabaClient}: the WebClient supplies the connector and the authorization.
 * <p>
 * Calls to the API happen often in burst, for example because an application page is refreshed and multiple API calls
 * are sent at once, or because a {@link org.springframework.security.access.prepost.PostFilter} operation tests every
 * element of a collection in turn. The answers are kept for 10 seconds, and a failure for 2 seconds. A server error or
 * an unreachable Baba is tried once more at once, without a pause. Each request to Baba waits at most 12 seconds, and a timeout
 * is not repeated. The claims of the user are never written to a log.
 */
public class RemoteBabaRoleAssignmentExtractor
  extends ClientBabaRoleAssignmentExtractor {

  /**
   * @param webclient an authorized web client that has access to the user API.
   * @param uri       the URI to the REST service.
   */
  public RemoteBabaRoleAssignmentExtractor(WebClient webclient, String uri) {
    this(webclient, uri, BabaClients.DEFAULT_TIMEOUT);
  }

  RemoteBabaRoleAssignmentExtractor(
    WebClient webclient,
    String uri,
    Duration timeout
  ) {
    super(
      BabaClients.standard(new WebClientBabaClient(webclient, uri, timeout))
    );
  }
}
