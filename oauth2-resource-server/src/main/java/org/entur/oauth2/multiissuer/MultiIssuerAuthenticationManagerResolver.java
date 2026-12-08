package org.entur.oauth2.multiissuer;

import com.nimbusds.jwt.JWTParser;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.entur.oauth2.AudienceValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.util.StringUtils;

/**
 * Resolve the @{@link AuthenticationManager} that should authenticate the current JWT token.
 * This is achieved by extracting the issuer from the token and matching it against either the Entur Partner or Entur Internal
 * Auth0 issuer URI.
 * The @{@link AuthenticationManager}s are instantiated during the first request and then cached.
 * If any of the issuers is not configured, then corresponding tokens will be rejected.
 * A token that cannot be parsed, or that comes from an issuer that is not configured, is rejected with an
 * {@link InvalidBearerTokenException}, so that the caller answers 401 and not 500.
 * <p>
 * A caller that has no servlet request, such as a service on Netty that reads the token from its own protocol, uses
 * {@link #authenticate(String)} with the bearer token itself.
 */
public class MultiIssuerAuthenticationManagerResolver
  implements AuthenticationManagerResolver<HttpServletRequest> {

  private final Logger logger = LoggerFactory.getLogger(this.getClass());

  private final String enturInternalAuth0Audience;
  private final List<String> enturInternalAuth0Audiences;
  private final String enturInternalAuth0Issuer;
  private final String enturPartnerAuth0Audience;
  private final List<String> enturPartnerAuth0Audiences;
  private final String enturPartnerAuth0Issuer;

  private final BearerTokenResolver resolver = new DefaultBearerTokenResolver();
  private final Map<String, AuthenticationManager> authenticationManagers =
    new ConcurrentHashMap<>();

  @Deprecated
  protected MultiIssuerAuthenticationManagerResolver(
    String enturInternalAuth0Audience,
    String enturInternalAuth0Issuer,
    String enturPartnerAuth0Audience,
    String enturPartnerAuth0Issuer,
    String auth0ClaimNamespace
  ) {
    this(
      enturInternalAuth0Audience,
      null,
      enturInternalAuth0Issuer,
      enturPartnerAuth0Audience,
      null,
      enturPartnerAuth0Issuer
    );
  }

  protected MultiIssuerAuthenticationManagerResolver(
    String enturInternalAuth0Audience,
    List<String> enturInternalAuth0Audiences,
    String enturInternalAuth0Issuer,
    String enturPartnerAuth0Audience,
    List<String> enturPartnerAuth0Audiences,
    String enturPartnerAuth0Issuer
  ) {
    this.enturInternalAuth0Audience = enturInternalAuth0Audience;
    this.enturInternalAuth0Audiences = enturInternalAuth0Audiences;
    this.enturInternalAuth0Issuer = enturInternalAuth0Issuer;
    this.enturPartnerAuth0Audience = enturPartnerAuth0Audience;
    this.enturPartnerAuth0Audiences = enturPartnerAuth0Audiences;
    this.enturPartnerAuth0Issuer = enturPartnerAuth0Issuer;
  }

  /**
   * Build a @{@link JwtDecoder} for Entur Internal Auth0 tenant.
   *
   * @return a @{@link JwtDecoder} for Auth0.
   */
  protected JwtDecoder enturInternalAuth0JwtDecoder() {
    OAuth2TokenValidator<Jwt> audienceValidator;
    if (
      enturInternalAuth0Audiences != null &&
      !enturInternalAuth0Audiences.isEmpty()
    ) {
      audienceValidator = new AudienceValidator(enturInternalAuth0Audiences);
    } else if (enturInternalAuth0Audience != null) {
      audienceValidator = new AudienceValidator(enturInternalAuth0Audience);
    } else {
      throw new IllegalStateException(
        "Either audience or audiences must be set for Entur Internal Auth0"
      );
    }

    NimbusJwtDecoder jwtDecoder = JwtDecoders.fromIssuerLocation(
      enturInternalAuth0Issuer
    );

    OAuth2TokenValidator<Jwt> withIssuer =
      JwtValidators.createDefaultWithIssuer(enturInternalAuth0Issuer);
    OAuth2TokenValidator<Jwt> withAudience =
      new DelegatingOAuth2TokenValidator<>(withIssuer, audienceValidator);
    jwtDecoder.setJwtValidator(withAudience);

    return jwtDecoder;
  }

  /**
   * Build a @{@link JwtDecoder} for Entur Partner Auth0 tenant.
   *
   * @return a @{@link JwtDecoder} for Auth0.
   */
  protected JwtDecoder enturPartnerAuth0JwtDecoder() {
    OAuth2TokenValidator<Jwt> audienceValidator;
    if (
      enturPartnerAuth0Audiences != null &&
      !enturPartnerAuth0Audiences.isEmpty()
    ) {
      audienceValidator = new AudienceValidator(enturPartnerAuth0Audiences);
    } else if (enturPartnerAuth0Audience != null) {
      audienceValidator = new AudienceValidator(enturPartnerAuth0Audience);
    } else {
      throw new IllegalStateException(
        "Either audience or audiences must be set for Entur Partner Auth0"
      );
    }

    NimbusJwtDecoder jwtDecoder = JwtDecoders.fromIssuerLocation(
      enturPartnerAuth0Issuer
    );

    OAuth2TokenValidator<Jwt> withIssuer =
      JwtValidators.createDefaultWithIssuer(enturPartnerAuth0Issuer);
    OAuth2TokenValidator<Jwt> withAudience =
      new DelegatingOAuth2TokenValidator<>(withIssuer, audienceValidator);
    jwtDecoder.setJwtValidator(withAudience);

    return jwtDecoder;
  }

  private JwtDecoder jwtDecoder(String issuer) {
    if (
      StringUtils.hasText(enturInternalAuth0Issuer) &&
      enturInternalAuth0Issuer.equals(issuer)
    ) {
      return enturInternalAuth0JwtDecoder();
    } else if (
      StringUtils.hasText(enturPartnerAuth0Issuer) &&
      enturPartnerAuth0Issuer.equals(issuer)
    ) {
      return enturPartnerAuth0JwtDecoder();
    } else {
      throw new InvalidBearerTokenException(
        "Received JWT token with unknown OAuth2 issuer"
      );
    }
  }

  private String toIssuer(HttpServletRequest request) {
    String token;
    try {
      token = this.resolver.resolve(request);
    } catch (Exception e) {
      throw new InvalidBearerTokenException(
        "Received a bearer token that cannot be parsed",
        e
      );
    }
    return toIssuer(token);
  }

  private String toIssuer(String token) {
    String issuer;
    try {
      issuer = JWTParser.parse(token).getJWTClaimsSet().getIssuer();
    } catch (Exception e) {
      throw new InvalidBearerTokenException(
        "Received a bearer token that cannot be parsed",
        e
      );
    }
    if (issuer == null) {
      throw new InvalidBearerTokenException(
        "Received JWT token with null OAuth2 issuer"
      );
    }
    logger.debug("Received JWT token from OAuth2 issuer {}", issuer);
    return issuer;
  }

  AuthenticationManager fromIssuer(String issuer) {
    return Optional
      .ofNullable(issuer)
      .map(this::jwtDecoder)
      .map(this::jwtAuthenticationProvider)
      .orElseThrow(() ->
        new InvalidBearerTokenException(
          "Received JWT token with null OAuth2 issuer"
        )
      )::authenticate;
  }

  @Override
  public AuthenticationManager resolve(HttpServletRequest request) {
    return this.authenticationManagers.computeIfAbsent(
        toIssuer(request),
        this::fromIssuer
      );
  }

  /**
   * Authenticate a bearer token that does not come from a servlet request: the token is parsed for its issuer, the
   * {@link AuthenticationManager} of that issuer validates it (signature, issuer, audience, expiry), and the result is
   * returned, a {@link org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken}
   * that holds the validated {@link Jwt}.
   *
   * @param bearerToken the token, without the {@code Bearer } prefix
   * @return the authenticated token
   * @throws InvalidBearerTokenException if the token is null, cannot be parsed, has no issuer or an issuer that is not
   *     configured, or is refused by the validation of its issuer; the same refusal as for a request, which the caller
   *     answers with 401
   * @throws IllegalArgumentException if the issuer is configured but cannot be reached when its decoder is first built;
   *     the decoder is built again at the next call
   * @throws org.springframework.security.authentication.AuthenticationServiceException if the keys of the issuer
   *     cannot be fetched for a key that the decoder has not seen
   *     (neither is a refusal of the token: the caller answers 5xx)
   */
  public Authentication authenticate(String bearerToken) {
    return this.authenticationManagers.computeIfAbsent(
        toIssuer(bearerToken),
        this::fromIssuer
      )
      .authenticate(new BearerTokenAuthenticationToken(bearerToken));
  }

  private JwtAuthenticationProvider jwtAuthenticationProvider(
    JwtDecoder jwtDecoder
  ) {
    return new JwtAuthenticationProvider(jwtDecoder);
  }
}
