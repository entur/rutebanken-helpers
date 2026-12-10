package org.entur.ror.permission;

import static org.entur.ror.permission.StubBaba.reply;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * The public extractors of this module over a stub Baba: that each is wired to the WebClient adapter and the standard
 * retry and cache. What the parts do is tested in {@link WebClientBabaClientTest}, in core's
 * {@code BabaClientContract} and in core's own tests.
 */
class RemoteBabaExtractorsTest {

  private static final String JSON = "application/json";

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  private static JwtAuthenticationToken token() {
    Jwt jwt = Jwt
      .withTokenValue("jwt")
      .header("alg", "none")
      .claims(claims ->
        claims.putAll(Map.of("sub", "subject-1", "iss", "https://example.org/"))
      )
      .build();
    return new JwtAuthenticationToken(jwt);
  }

  private static WebClient webClient() {
    return WebClient
      .builder()
      .clientConnector(new JdkClientHttpConnector())
      .filter((request, next) ->
        next.exchange(
          ClientRequest
            .from(request)
            .headers(headers ->
              headers.set(HttpHeaders.AUTHORIZATION, "Bearer web-tok-1")
            )
            .build()
        )
      )
      .build();
  }

  @Test
  void roleAssignmentsAreAskedOnceForABurst() throws IOException {
    try (StubBaba baba = new StubBaba()) {
      baba.then(reply(200, JSON, "[{\"r\":\"viewer\",\"o\":\"RB\"}]"));
      RemoteBabaRoleAssignmentExtractor extractor =
        new RemoteBabaRoleAssignmentExtractor(webClient(), baba.baseUrl());

      for (int i = 0; i < 5; i++) {
        List<RoleAssignment> roles = extractor.getRoleAssignmentsForUser(
          token()
        );
        assertEquals("viewer", roles.get(0).r);
      }

      assertEquals(1, baba.seen.size());
      assertEquals("/roleAssignments", baba.seen.get(0).path());
    }
  }

  @Test
  void theNamesOfTheUserAreAskedOnceForABurst() throws IOException {
    try (StubBaba baba = new StubBaba()) {
      baba.then(
        reply(
          200,
          JSON,
          "[{\"username\":\"kari\",\"isClient\":false,\"contactDetails\":{\"firstName\":\"Kari\",\"lastName\":\"Nordmann\"}}]"
        )
      );
      RemoteBabaUserInfoExtractor extractor = new RemoteBabaUserInfoExtractor(
        webClient(),
        baba.baseUrl()
      );
      SecurityContextHolder.getContext().setAuthentication(token());

      assertEquals("Kari Nordmann", extractor.getPreferredName());
      assertEquals("kari", extractor.getPreferredUsername());

      assertEquals(1, baba.seen.size());
      assertEquals("/authenticatedUser", baba.seen.get(0).path());
    }
  }
}
