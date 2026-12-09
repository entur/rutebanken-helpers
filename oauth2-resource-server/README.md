# OAuth2 Resource Server Helper Library

Token validation for a Spring Boot application that acts as an OAuth2 resource server: multi-issuer JWT validation, audience validation and user information from a JWT.

The module has no HTTP client, so it brings none of webflux, Reactor Netty or the OAuth2 client. For the authorized `WebClient`, which needs those, see [oauth2](../oauth2/README.md). The `oauth2` module depends on this module, and the classes are in the same packages whichever of the two you use.

## Dependencies

```xml
<dependency>
    <groupId>org.entur.ror.helpers</groupId>
    <artifactId>oauth2-resource-server</artifactId>
    <version>${rutebanken-helpers.version}</version>
</dependency>
```

## Main Components

### MultiIssuerAuthenticationManagerResolverBuilder
Support multiple JWT issuers in a single application:

```java
MultiIssuerAuthenticationManagerResolver resolver =
    new MultiIssuerAuthenticationManagerResolverBuilder()
        .withEnturInternalAuth0Issuer("https://internal.auth0.com/")
        .withEnturInternalAuth0Audience("internal-api")
        .withEnturPartnerAuth0Issuer("https://partner.auth0.com/")
        .withEnturPartnerAuth0Audience("partner-api")
        .build();
```

The resolver answers 401 for a token from an unknown issuer, a token that cannot be parsed and a token with no issuer.

A service that has no servlet request (one that reads the token from its own protocol, on Netty for example) gives the token itself to `authenticate`:

```java
Authentication authentication = resolver.authenticate(bearerToken); // without the "Bearer " prefix
Jwt jwt = ((JwtAuthenticationToken) authentication).getToken();    // subject, issuer, expiry, claims
```

A token that is null, cannot be parsed, has no issuer or an issuer that is not configured, or is refused by the validation of its issuer (signature, audience, expiry) throws `InvalidBearerTokenException`, the exception that the filter answers 401 for. An issuer that cannot be reached is not a refusal of the token, and throws something else, as it does for a request: `IllegalArgumentException` when the decoder of the issuer is first built (it is built again at the next call), and `AuthenticationServiceException` when a key that the decoder has not seen cannot be fetched. A caller answers 5xx for those. The servlet API is only needed by the request-based `resolve`; `authenticate` loads and runs without it.

### AudienceValidator
Validate that JWT tokens contain the expected audience claim:

```java
OAuth2TokenValidator<Jwt> audienceValidator =
    new AudienceValidator("your-api-audience");
```

A token with no audience claim is refused.

### DefaultJwtUserInfoExtractor
Extract user information from standard OIDC JWT claims:

```java
DefaultJwtUserInfoExtractor extractor = new DefaultJwtUserInfoExtractor();
String preferredName = extractor.getPreferredName();
```

## Custom OAuth2 Claims

The library uses standard OAuth2 claim names:

- `roles`: User roles
- `role_assignments`: Detailed role assignments with organization context
- `permissions`: User permissions

## License

Licensed under the EUPL, Version 1.2 or later.

## Links

- [GitHub Repository](https://github.com/entur/rutebanken-helpers)
- [Back to root](../README.md)
