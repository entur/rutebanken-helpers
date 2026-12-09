# permission-store-proxy

## Overview

The Baba types (`AuthenticatedUser`, `BabaUser`, `BabaContactDetails`) and `BabaRoleAssignmentExtractor` live in `permission-store-core`; this module is the `WebClient` adapter and depends on it.

The `permission-store-proxy` module is a Java library that provides OAuth2-based authentication and authorization integration with the Entur organization repository (Baba). It extracts role assignments and user information from authenticated JWT tokens and retrieves detailed permissions from the Baba service.

## Purpose

This module serves as a proxy/adapter layer between Spring Security OAuth2 authentication and the Entur Baba user/organization management system. It enables applications to:

1. Extract authenticated user information from JWT tokens
2. Retrieve role assignments for users from the Baba API
3. Cache user information and role assignments for performance
4. Support multiple authentication issuers (Internal, Partner)

## Key Components

### Authentication Models

- **`AuthenticatedUser`** (in permission-store-core): Represents an OAuth2 authenticated user or M2M client, extracted from JWT tokens
  - Supports multiple issuers (Internal, Partner)
  - Includes subject, organisation ID, permissions, issuer, and username
  - Distinguishes between end users and machine-to-machine clients
  - Provides DTO for serialization

- **`BabaUser`** (in permission-store-core): Details about a user account in Baba database or M2M client
  - Contains username, client flag, and contact details

- **`BabaContactDetails`** (in permission-store-core): Contact information for users

### Role Assignment Extractors

- **`BabaRoleAssignmentExtractor`** (in permission-store-core): Abstract base class implementing `RoleAssignmentExtractor`
  - Validates JWT authentication
  - Delegates to concrete implementations for actual role retrieval

- **`RemoteBabaRoleAssignmentExtractor`**: a `ClientBabaRoleAssignmentExtractor` (core) over `CachingBabaClient(RetryingBabaClient(WebClientBabaClient, 2))`, built in `RemoteBabaClients`
  - Uses Spring WebClient for HTTP calls
  - 10-second answer cache and 2-second failure cache, shared by the callers of one user
  - One repeat for a server error or an unreachable Baba, at once; a 401 is repeated once
  - POST to `/roleAssignments` endpoint with authenticated user details

### User Information Extractors

- **`RemoteBabaUserInfoExtractor`**: a `ClientBabaUserInfoExtractor` (core) over the same composition, so it implements the `UserInfoExtractor` interface
  - Retrieves user information from Baba API
  - Same caches and repeats as the role assignment extractor
  - POST to `/authenticatedUser` endpoint
  - Provides preferred name and username for display; the JWT is read from the security context of the calling thread

## Architecture

### Dependency Graph

```
permission-store-proxy
├── permission-store-core (sibling module)
├── organisation (sibling module)
├── oauth2-resource-server (sibling module)
├── caffeine (caching, through permission-store-core's CachingBabaClient)
└── Spring WebFlux (reactive WebClient)
```

### Authentication Flow

1. Spring Security validates JWT token
2. `AuthenticatedUser.of()` extracts claims from `JwtAuthenticationToken`
3. Role/user info extractors use `AuthenticatedUser` to query Baba API
4. Results are cached for 10 seconds to optimize repeated requests
5. Applications use role assignments for authorization decisions

## Configuration

### JWT Token Claims

The module expects the following JWT claims:

- **Standard claims**: `sub` (subject), `iss` (issuer)
- **Custom claims**:
  - `https://entur.io/organisationID`: Organisation ID (required for Internal/Partner users)
  - `permissions`: List of permission strings (legacy)

### Supported Issuers

**Internal (Entur employees)**:
- `https://internal.dev.entur.org/`
- `https://internal.staging.entur.org/`
- `https://internal.entur.org/`

**Partner (External partners)**:
- `https://partner.dev.entur.org/`
- `https://partner.staging.entur.org/`
- `https://partner.entur.org/`

## Usage

### Setting up Role Assignment Extractor

```java
WebClient authorizedWebClient = WebClient.builder()
    .baseUrl("https://baba-api-url")
    .defaultHeader("Authorization", "Bearer " + token)
    .build();

RoleAssignmentExtractor extractor = new RemoteBabaRoleAssignmentExtractor(
    authorizedWebClient,
    "https://baba-api-url"
);

// Use with Spring Security
List<RoleAssignment> roles = extractor.getRoleAssignmentsForUser(authentication);
```

### Setting up User Info Extractor

```java
UserInfoExtractor userInfoExtractor = new RemoteBabaUserInfoExtractor(
    authorizedWebClient,
    "https://baba-api-url"
);

String preferredName = userInfoExtractor.getPreferredName();
String username = userInfoExtractor.getPreferredUsername();
```

## Caching Strategy

Both extractors keep answers in `CachingBabaClient` (Caffeine) with:
- **TTL**: 10 seconds for an answer, 2 seconds for a `BabaException`, which is thrown again
- **Bound**: 10,000 entries for each question (role assignments, user)
- **Rationale**: Reduces load during burst requests (e.g., page refresh, @PostFilter operations)

## Error Handling

### Retry Logic
- A server error or an unreachable Baba is tried once more, at once (`RetryingBabaClient`, 2 attempts, no backoff)
- A timeout is not repeated; each request waits at most 12 seconds
- A 401 is repeated once, with the token that the WebClient's filter now sends
- HTTP 4xx errors are a `BabaException` (`CLIENT_ERROR`), not repeated; the payload is not logged

### Validation
- Missing subject or issuer throws `NullPointerException`
- Missing organisation ID for Internal/Partner users throws `IllegalArgumentException`
- Non-JWT authentication throws `AccessDeniedException`

## Migration Notes

The codebase includes several `TODO Permission Store migration` comments indicating ongoing migration work:
- Legacy `permissions` claim will be removed

## Testing

`WebClientBabaClientTest` runs the core's `BabaClientContract` on the WebClient adapter and adds its own cases: the codec limit, the request, the logging, the construction and the mapping of the exceptions of the pipeline. `WebClientBabaClientNettyTest` runs the same on Reactor Netty.

`RemoteBabaRoleAssignmentExtractorTest` and `RemoteBabaUserInfoExtractorTest` test the `Remote*` extractors through a real WebClient against `StubBaba` (core test-jar): the burst, the failure cache, that the timeout reaches the adapter, the relative uri, the log lines after a 4xx, and for the user the security context and the errors. The repeats and the 401 with a new token are tested in the contract and in the core's decorator tests. `RemoteBabaTestSupport` holds their shared helpers. `AuthenticatedUser` is tested in `permission-store-core`.

## License

Licensed under EUPL v1.2 - See pom.xml for details.

## Related Modules

- **organisation**: Defines `RoleAssignment` and `RoleAssignmentExtractor` interfaces
- **oauth2-resource-server**: JWT validation and user information helpers

## WebClientBabaClient

- `WebClientBabaClient` is a `BabaClient` on a caller's `WebClient`. The `Remote*` extractors are built on it, composed as `CachingBabaClient(RetryingBabaClient(...), 10 s, 2 s, 10_000)` in `RemoteBabaClients`, which is package-private: the public constructors of the extractors keep their signatures.
- The status decides the kind before the body is read. An error body is cancelled (subscribed and disposed), not drained with `releaseBody()`: `exchangeToMono` drains an unread body before it propagates an error, so a stalled 401/403/503 body would hold the error until the timeout. `aRefusalIsUnauthorizedEvenWhenTheBodyStalls` and its siblings keep this true.
- An answer is read with `DataBufferUtils.join` under the codecs' `maxInMemorySize` (the byte-array decoder of `strategies()`, Spring's 256 KiB if there is none). It is not read with `bodyToMono`: that parses the Content-Type header, so `garbage` fails, and the body text must not reach Spring's decoder logging.
- `roleAssignments` uses `BabaWireFormat.UnknownFields.IGNORE` (lenient, as the `Remote*` extractors read them: Spring's Jackson decoder ignores unknown properties). `user` reads through `BabaWireFormat.user`: scalars are coerced as Jackson does by default, and a field given twice is `BAD_RESPONSE`.
- The `uri` is expanded with `.uri(baseUrl, builder -> builder.path(path).build())`, so a relative uri (such as `/users`) resolves against the WebClient's base URL. Trailing slashes are dropped. Only a null is refused at construction. `WebClientBabaClientTest.aRelativeUriResolvesAgainstTheBaseUrlOfTheWebClient` and the `Remote*` tests pin it.
- The request body is sent as bytes so Spring does not log the claims at DEBUG. `WebClientBabaClientTest.theBodyOfTheRequestIsNotLoggedAtDebug` checks it with `org.springframework` at DEBUG and requires a DEBUG line to be captured.
- Timeouts: `.timeout(timeout)` covers the filter (the token), the connect, the headers and the body. `block()` throws the `java.util.concurrent.TimeoutException` wrapped in a Reactor exception, so the cause chain is searched, not the top-level type. A `WebClientRequestException` is `UNREACHABLE` if its chain has a `ConnectException` or an `HttpConnectTimeoutException` (a connect that failed or was too slow). Otherwise it is `TIMEOUT` if its chain has a timeout: a `TimeoutException`, `SocketTimeoutException`, `HttpTimeoutException`, or a cause whose class name ends in `TimeoutException` (Netty's read timeout, matched by name so that main code needs no Netty class).
- Interrupts: `block()` throws a Reactor exception with an `InterruptedException` cause. The adapter maps it to `UNREACHABLE` and sets the flag again if it is not set. With Reactor 3.8.8, on JDK 17.0.13 and 25, the flag was already set when the exception was caught, so the adapter's own `interrupt()` is not exercised by the contract.
- No `io.netty` or `reactor.netty` class may be referenced in this module: the caller provides the connector. Check with `grep -rn netty permission-store-proxy/src/main`.
- The contract test (`WebClientBabaClientTest extends BabaClientContract`, from the core's test-jar) uses an exchange filter that rotates the token after a 401, so the Authorization header of each request is checked. `WebClientBabaClientNettyTest` runs the same cases on `ReactorClientHttpConnector` (test scope `reactor-netty-http`), and adds a Netty read timeout (TIMEOUT) and a Netty connect timeout (UNREACHABLE).
