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
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationServiceException;
import tools.jackson.databind.json.JsonMapper;

/**
 * An issuer that cannot be reached is not a token that is refused: {@code authenticate(String)} and the filter both
 * fail with an exception that is not an InvalidBearerTokenException, so that a caller answers 5xx and not 401.
 */
class MultiIssuerIssuerUnavailableTest {

  private static final String AUDIENCE = "https://api.test";
  private static final JsonMapper JSON = new JsonMapper();

  private static String token(RSAKey signedWith, String issuer)
    throws Exception {
    SignedJWT jwt = new SignedJWT(
      new JWSHeader.Builder(JWSAlgorithm.RS256)
        .keyID(signedWith.getKeyID())
        .build(),
      new JWTClaimsSet.Builder()
        .issuer(issuer)
        .subject("someone")
        .claim("aud", AUDIENCE)
        .expirationTime(new Date(System.currentTimeMillis() + 3_600_000))
        .build()
    );
    jwt.sign(new RSASSASigner(signedWith));
    return jwt.serialize();
  }

  @Test
  void anIssuerThatCannotBeReachedWhenItsDecoderIsBuiltIsNotARefusal() {
    String issuer = "http://127.0.0.1:1/";
    MultiIssuerAuthenticationManagerResolver resolver =
      new MultiIssuerAuthenticationManagerResolverBuilder()
        .withEnturInternalAuth0Issuer(issuer)
        .withEnturInternalAuth0Audience(AUDIENCE)
        .build();
    String token = new PlainJWT(
      new JWTClaimsSet.Builder().issuer(issuer).build()
    )
      .serialize();

    assertThrows(
      IllegalArgumentException.class,
      () -> resolver.authenticate(token)
    );
    // nothing is kept of the failure: the next call tries again, and fails the same way
    assertThrows(
      IllegalArgumentException.class,
      () -> resolver.authenticate(token)
    );
  }

  @Test
  void keysThatCannotBeFetchedOnceTheDecoderExistsAreNotARefusalEither()
    throws Exception {
    RSAKey known = new RSAKeyGenerator(2048).keyID("k1").generate();
    RSAKey rotated = new RSAKeyGenerator(2048).keyID("k2").generate();
    HttpServer server = HttpServer.create(
      new InetSocketAddress("127.0.0.1", 0),
      0
    );
    String issuer = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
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
          body = new JWKSet(known.toPublicJWK()).toString();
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
    MultiIssuerAuthenticationManagerResolver resolver =
      new MultiIssuerAuthenticationManagerResolverBuilder()
        .withEnturInternalAuth0Issuer(issuer)
        .withEnturInternalAuth0Audience(AUDIENCE)
        .build();

    assertEquals(
      true,
      resolver.authenticate(token(known, issuer)).isAuthenticated()
    );
    server.stop(0);

    // a key the decoder has not seen makes it ask the issuer again, which is not there
    assertThrows(
      AuthenticationServiceException.class,
      () -> resolver.authenticate(token(rotated, issuer))
    );
  }
}
