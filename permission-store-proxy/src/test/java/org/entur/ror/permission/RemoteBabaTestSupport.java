package org.entur.ror.permission;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.WebClient;

/** What the {@code Remote*} extractor tests share: a token, and a stub Baba behind a WebClient. */
final class RemoteBabaTestSupport {

  static final String JSON = "application/json";
  static final String SUBJECT = "subject-1";
  static final String ROLES = "[{\"r\":\"viewer\",\"o\":\"RB\"}]";
  /** A bound that a call with a stub answer does not reach. */
  static final Duration PATIENT = Duration.ofSeconds(2);

  private RemoteBabaTestSupport() {}

  static JwtAuthenticationToken token(String subject) {
    Jwt jwt = Jwt
      .withTokenValue("jwt-of-" + subject)
      .header("alg", "none")
      .claims(claims ->
        claims.putAll(Map.of("sub", subject, "iss", "https://example.org/"))
      )
      .build();
    return new JwtAuthenticationToken(jwt);
  }

  static List<String> roleNames(List<RoleAssignment> roles) {
    return roles.stream().map(role -> role.r).toList();
  }

  /**
   * A stub Baba and a WebClient on the JDK connector. The WebClient's filter stands in for the OAuth2 filter of the
   * application: it sends the token of the service.
   */
  static final class Harness implements AutoCloseable {

    final StubBaba stub;

    Harness() throws IOException {
      stub = new StubBaba();
    }

    WebClient webClient() {
      return WebClient
        .builder()
        .clientConnector(new JdkClientHttpConnector())
        .filter(tokenFilter())
        .build();
    }

    /** As {@link #webClient()}, with the stub Baba as the base URL, so that a relative uri resolves against it. */
    WebClient webClientWithBaseUrl() {
      return WebClient
        .builder()
        .baseUrl(stub.baseUrl())
        .clientConnector(new JdkClientHttpConnector())
        .filter(tokenFilter())
        .build();
    }

    private static ExchangeFilterFunction tokenFilter() {
      return (request, next) ->
        next.exchange(
          ClientRequest
            .from(request)
            .headers(headers ->
              headers.set(HttpHeaders.AUTHORIZATION, "Bearer web-tok-1")
            )
            .build()
        );
    }

    @Override
    public void close() {
      stub.close();
    }
  }
}
