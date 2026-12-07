package org.entur.oauth2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

class AudienceValidatorTest {

  private static Jwt tokenFor(Object audience) {
    return Jwt
      .withTokenValue("token")
      .header("alg", "none")
      .claim("aud", audience)
      .issuedAt(Instant.now())
      .expiresAt(Instant.now().plusSeconds(60))
      .build();
  }

  @Test
  void acceptsTheAudience() {
    OAuth2TokenValidatorResult result = new AudienceValidator("api")
      .validate(tokenFor("api"));

    assertFalse(result.hasErrors());
  }

  @Test
  void acceptsATokenWhoseAudienceListHoldsTheAudience() {
    OAuth2TokenValidatorResult result = new AudienceValidator("api")
      .validate(tokenFor(List.of("userinfo", "api")));

    assertFalse(result.hasErrors());
  }

  @Test
  void acceptsAnyOfSeveralAudiences() {
    AudienceValidator validator = new AudienceValidator(List.of("a", "b"));

    assertFalse(validator.validate(tokenFor("a")).hasErrors());
    assertFalse(validator.validate(tokenFor("b")).hasErrors());
  }

  @Test
  void refusesAnotherAudience() {
    OAuth2TokenValidatorResult result = new AudienceValidator("api")
      .validate(tokenFor("someone-else"));

    assertTrue(result.hasErrors());
    assertEquals(
      "invalid_token",
      result.getErrors().iterator().next().getErrorCode()
    );
  }

  @Test
  void refusesATokenWithNoAudience() {
    Jwt token = Jwt
      .withTokenValue("token")
      .header("alg", "none")
      .claim("sub", "someone")
      .build();

    assertTrue(new AudienceValidator("api").validate(token).hasErrors());
  }

  @Test
  void needsAudiences() {
    assertThrows(
      NullPointerException.class,
      () -> new AudienceValidator((List<String>) null)
    );
  }
}
