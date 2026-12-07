package org.entur.oauth2.multiissuer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;

class MultiIssuerAuthenticationManagerResolverTest {

  private MultiIssuerAuthenticationManagerResolver multiIssuerAuthenticationManagerResolver;

  @BeforeEach
  void setup() {
    multiIssuerAuthenticationManagerResolver =
      new MultiIssuerAuthenticationManagerResolverBuilder().build();
  }

  @Test
  void testUnknownIssuer() {
    assertThrows(
      InvalidBearerTokenException.class,
      () -> multiIssuerAuthenticationManagerResolver.fromIssuer("unknown")
    );
  }

  @Test
  void testNullIssuer() {
    assertThrows(
      InvalidBearerTokenException.class,
      () -> multiIssuerAuthenticationManagerResolver.fromIssuer(null)
    );
  }

  @Test
  void testBuilderWithMultipleAudiences() {
    MultiIssuerAuthenticationManagerResolver resolver =
      new MultiIssuerAuthenticationManagerResolverBuilder()
        .withEnturPartnerAuth0Audiences(List.of("audience1", "audience2"))
        .withEnturPartnerAuth0Issuer("https://partner.auth0.com/")
        .build();

    // Just verify that the builder accepts multiple audiences and creates a resolver
    assertThrows(
      InvalidBearerTokenException.class,
      () -> resolver.fromIssuer("unknown")
    );
  }

  @Test
  void testBuilderWithSingleAudience() {
    MultiIssuerAuthenticationManagerResolver resolver =
      new MultiIssuerAuthenticationManagerResolverBuilder()
        .withEnturPartnerAuth0Audience("single-audience")
        .withEnturPartnerAuth0Issuer("https://partner.auth0.com/")
        .build();

    // Just verify backward compatibility
    assertThrows(
      InvalidBearerTokenException.class,
      () -> resolver.fromIssuer("unknown")
    );
  }

  @Test
  void testEnturInternalWithMultipleAudiences() {
    MultiIssuerAuthenticationManagerResolver resolver =
      new MultiIssuerAuthenticationManagerResolverBuilder()
        .withEnturInternalAuth0Audiences(List.of("audience1", "audience2"))
        .withEnturInternalAuth0Issuer("https://internal.auth0.com/")
        .build();

    // Just verify that the builder accepts multiple audiences and creates a resolver
    assertThrows(
      InvalidBearerTokenException.class,
      () -> resolver.fromIssuer("unknown")
    );
  }

  @Test
  void testEnturInternalWithSingleAudience() {
    MultiIssuerAuthenticationManagerResolver resolver =
      new MultiIssuerAuthenticationManagerResolverBuilder()
        .withEnturInternalAuth0Audience("single-audience")
        .withEnturInternalAuth0Issuer("https://internal.auth0.com/")
        .build();

    // Just verify backward compatibility
    assertThrows(
      InvalidBearerTokenException.class,
      () -> resolver.fromIssuer("unknown")
    );
  }

  @Test
  void testUnknownIssuerIsRefusedWithUnauthorized() throws Exception {
    String token = new PlainJWT(
      new JWTClaimsSet.Builder().issuer("https://unknown.example/").build()
    )
      .serialize();

    assertEquals(401, statusOf("Bearer " + token));
  }

  @Test
  void testMalformedTokenIsRefusedWithUnauthorized() throws Exception {
    assertEquals(401, statusOf("Bearer not.a.token"));
  }

  @Test
  void testTokenWithoutIssuerIsRefusedWithUnauthorized() throws Exception {
    String token = new PlainJWT(new JWTClaimsSet.Builder().build()).serialize();

    assertEquals(401, statusOf("Bearer " + token));
  }

  /** The status that the bearer token filter answers when it authenticates a request with this header. */
  private int statusOf(String authorization) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
    request.addHeader("Authorization", authorization);
    MockHttpServletResponse response = new MockHttpServletResponse();
    new BearerTokenAuthenticationFilter(
      multiIssuerAuthenticationManagerResolver
    )
      .doFilter(request, response, (req, res) -> {});
    return response.getStatus();
  }
}
