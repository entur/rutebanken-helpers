package org.entur.oauth2;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import org.entur.oauth2.multiissuer.MultiIssuerAuthenticationManagerResolver;
import org.entur.oauth2.multiissuer.MultiIssuerAuthenticationManagerResolverBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;

/**
 * Validates tokens through the filter that a request passes, against two issuers that serve their
 * discovery document and keys from this machine: the answer is 200 for a valid token and 401 for any other.
 */
class MultiIssuerTokenValidationTest {

  private static final String INTERNAL_AUDIENCE = "https://internal-api.test";
  private static final String PARTNER_AUDIENCE = "https://partner-api.test";

  private static RSAKey key;
  private static RSAKey strangerKey;
  private static HttpServer internalServer;
  private static HttpServer partnerServer;
  private static String internalIssuer;
  private static String partnerIssuer;
  private static MultiIssuerAuthenticationManagerResolver resolver;

  @BeforeAll
  static void start() throws Exception {
    key = new RSAKeyGenerator(2048).keyID("k1").generate();
    strangerKey = new RSAKeyGenerator(2048).keyID("k1").generate();
    internalServer = server();
    partnerServer = server();
    internalIssuer =
      "http://127.0.0.1:" + internalServer.getAddress().getPort() + "/";
    partnerIssuer =
      "http://127.0.0.1:" + partnerServer.getAddress().getPort() + "/";
    serve(internalServer, internalIssuer);
    serve(partnerServer, partnerIssuer);
    resolver =
      new MultiIssuerAuthenticationManagerResolverBuilder()
        .withEnturInternalAuth0Issuer(internalIssuer)
        .withEnturInternalAuth0Audiences(
          List.of(INTERNAL_AUDIENCE, "https://second.test")
        )
        .withEnturPartnerAuth0Issuer(partnerIssuer)
        .withEnturPartnerAuth0Audience(PARTNER_AUDIENCE)
        .build();
  }

  @AfterAll
  static void stop() {
    internalServer.stop(0);
    partnerServer.stop(0);
  }

  private static HttpServer server() throws Exception {
    return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
  }

  private static void serve(HttpServer server, String issuer) {
    server.createContext(
      "/",
      exchange -> {
        String path = exchange.getRequestURI().getPath();
        String body = null;
        if (path.endsWith("openid-configuration")) {
          body =
            "{\"issuer\":\"" +
            issuer +
            "\",\"jwks_uri\":\"" +
            issuer +
            "jwks.json\",\"subject_types_supported\":[\"public\"],\"id_token_signing_alg_values_supported\":[\"RS256\"]}";
        } else if (path.endsWith("jwks.json")) {
          body = new JWKSet(key.toPublicJWK()).toString();
        }
        if (body == null) {
          exchange.sendResponseHeaders(404, -1);
        } else {
          byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
        }
        exchange.close();
      }
    );
    server.start();
  }

  private static String token(
    String issuer,
    Object audience,
    RSAKey signedWith,
    long expiresInSeconds
  ) throws Exception {
    JWTClaimsSet claims = new JWTClaimsSet.Builder()
      .issuer(issuer)
      .subject("someone")
      .claim("aud", audience)
      .expirationTime(
        new Date(System.currentTimeMillis() + expiresInSeconds * 1000)
      )
      .build();
    SignedJWT jwt = new SignedJWT(
      new JWSHeader.Builder(JWSAlgorithm.RS256)
        .keyID(signedWith.getKeyID())
        .build(),
      claims
    );
    jwt.sign(new RSASSASigner(signedWith));
    return jwt.serialize();
  }

  private static int statusOf(String token) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
    request.addHeader("Authorization", "Bearer " + token);
    MockHttpServletResponse response = new MockHttpServletResponse();
    try {
      new BearerTokenAuthenticationFilter(resolver)
        .doFilter(request, response, new MockFilterChain());
    } finally {
      SecurityContextHolder.clearContext();
    }
    return response.getStatus();
  }

  @Test
  void acceptsATokenOfTheInternalIssuerForItsAudience() throws Exception {
    assertEquals(
      200,
      statusOf(token(internalIssuer, INTERNAL_AUDIENCE, key, 3600))
    );
  }

  @Test
  void acceptsAnyOfTheAudiencesOfTheInternalIssuer() throws Exception {
    assertEquals(
      200,
      statusOf(token(internalIssuer, "https://second.test", key, 3600))
    );
  }

  @Test
  void acceptsATokenWhoseAudienceIsAList() throws Exception {
    assertEquals(
      200,
      statusOf(
        token(internalIssuer, List.of("x", INTERNAL_AUDIENCE), key, 3600)
      )
    );
  }

  @Test
  void acceptsATokenOfThePartnerIssuerForItsAudience() throws Exception {
    assertEquals(
      200,
      statusOf(token(partnerIssuer, PARTNER_AUDIENCE, key, 3600))
    );
  }

  @Test
  void eachIssuerHasItsOwnAudiences() throws Exception {
    assertEquals(
      401,
      statusOf(token(partnerIssuer, INTERNAL_AUDIENCE, key, 3600))
    );
    assertEquals(
      401,
      statusOf(token(internalIssuer, PARTNER_AUDIENCE, key, 3600))
    );
  }

  @Test
  void refusesAnotherAudience() throws Exception {
    assertEquals(
      401,
      statusOf(token(internalIssuer, "https://nobody.test", key, 3600))
    );
  }

  @Test
  void refusesAnExpiredToken() throws Exception {
    assertEquals(
      401,
      statusOf(token(internalIssuer, INTERNAL_AUDIENCE, key, -3600))
    );
  }

  @Test
  void refusesATokenSignedWithAnotherKey() throws Exception {
    assertEquals(
      401,
      statusOf(token(internalIssuer, INTERNAL_AUDIENCE, strangerKey, 3600))
    );
  }

  @Test
  void refusesAnUnsignedToken() throws Exception {
    String unsigned = new PlainJWT(
      new JWTClaimsSet.Builder()
        .issuer(internalIssuer)
        .claim("aud", INTERNAL_AUDIENCE)
        .expirationTime(new Date(System.currentTimeMillis() + 3_600_000))
        .build()
    )
      .serialize();

    assertEquals(401, statusOf(unsigned));
  }

  @Test
  void refusesATokenOfAnIssuerThatIsNotConfigured() throws Exception {
    assertEquals(
      401,
      statusOf(token("https://untrusted.test/", INTERNAL_AUDIENCE, key, 3600))
    );
  }

  @Test
  void refusesATokenWithNoAudience() throws Exception {
    JWTClaimsSet claims = new JWTClaimsSet.Builder()
      .issuer(internalIssuer)
      .subject("someone")
      .expirationTime(new Date(System.currentTimeMillis() + 3_600_000))
      .build();
    SignedJWT jwt = new SignedJWT(
      new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
      claims
    );
    jwt.sign(new RSASSASigner(key));

    assertEquals(401, statusOf(jwt.serialize()));
  }
}
