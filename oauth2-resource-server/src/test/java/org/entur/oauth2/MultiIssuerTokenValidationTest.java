package org.entur.oauth2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
import java.util.Map;
import org.entur.oauth2.multiissuer.MultiIssuerAuthenticationManagerResolver;
import org.entur.oauth2.multiissuer.MultiIssuerAuthenticationManagerResolverBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.databind.json.JsonMapper;

/**
 * Validates tokens through the filter that a request passes, against two issuers that serve their
 * discovery document and keys from this machine: the answer is 200 for a valid token and 401 for any other.
 * The same tokens are given to {@code authenticate(String)}, which is for a caller with no request: a valid token is
 * authenticated, any other is refused with the exception that the filter answers 401 for.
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
  private static final JsonMapper JSON = new JsonMapper();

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
            JSON.writeValueAsString(
              Map.of(
                "issuer",
                issuer,
                "jwks_uri",
                issuer + "jwks.json",
                "subject_types_supported",
                List.of("public"),
                "id_token_signing_alg_values_supported",
                List.of("RS256")
              )
            );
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
    JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
      .issuer(issuer)
      .subject("someone")
      .expirationTime(
        new Date(System.currentTimeMillis() + expiresInSeconds * 1000)
      );
    if (audience != null) {
      claims.claim("aud", audience);
    }
    SignedJWT jwt = new SignedJWT(
      new JWSHeader.Builder(JWSAlgorithm.RS256)
        .keyID(signedWith.getKeyID())
        .build(),
      claims.build()
    );
    jwt.sign(new RSASSASigner(signedWith));
    return jwt.serialize();
  }

  private static int statusOf(String token) throws Exception {
    return BearerTokenStatus.statusOf(resolver, "Bearer " + token);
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
    assertEquals(401, statusOf(token(internalIssuer, null, key, 3600)));
  }

  @Test
  void authenticatesATokenWithoutARequestAndReturnsItsClaims()
    throws Exception {
    Authentication authentication = resolver.authenticate(
      token(internalIssuer, INTERNAL_AUDIENCE, key, 3600)
    );

    JwtAuthenticationToken jwt = (JwtAuthenticationToken) authentication;
    assertEquals("someone", jwt.getToken().getSubject());
    assertEquals(internalIssuer, jwt.getToken().getIssuer().toString());
    assertEquals(true, jwt.getToken().getExpiresAt() != null);
  }

  @Test
  void authenticatesATokenOfEachIssuerWithoutARequest() throws Exception {
    assertEquals(
      true,
      resolver
        .authenticate(token(partnerIssuer, PARTNER_AUDIENCE, key, 3600))
        .isAuthenticated()
    );
  }

  @Test
  void refusesWithoutARequestWhatItRefusesWithOne() throws Exception {
    List<String> refused = List.of(
      token(internalIssuer, "https://nobody.test", key, 3600),
      token(partnerIssuer, INTERNAL_AUDIENCE, key, 3600),
      token(internalIssuer, INTERNAL_AUDIENCE, key, -3600),
      token(internalIssuer, INTERNAL_AUDIENCE, strangerKey, 3600),
      token(internalIssuer, null, key, 3600),
      token("https://untrusted.test/", INTERNAL_AUDIENCE, key, 3600),
      new PlainJWT(
        new JWTClaimsSet.Builder()
          .issuer(internalIssuer)
          .claim("aud", INTERNAL_AUDIENCE)
          .expirationTime(new Date(System.currentTimeMillis() + 3_600_000))
          .build()
      )
        .serialize(),
      "not.a.token",
      "",
      " "
    );

    for (String token : refused) {
      assertThrows(
        InvalidBearerTokenException.class,
        () -> resolver.authenticate(token),
        "accepted: " + token
      );
      // the filter gives 401 to each of them as well
      assertEquals(401, statusOf(token), "not 401 for the request: " + token);
    }
  }

  @Test
  void refusesANullTokenWithoutARequest() {
    assertThrows(
      InvalidBearerTokenException.class,
      () -> resolver.authenticate(null)
    );
  }
}
