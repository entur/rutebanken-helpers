# Permission Store Proxy

A Java library that provides OAuth2-based authentication and authorization integration with the Entur organization repository (Baba).

The Baba types (`AuthenticatedUser`, `BabaUser`, `BabaContactDetails`) and `BabaRoleAssignmentExtractor` live in `permission-store-core`; this module is the `WebClient` adapter and depends on it. For a service without webflux use `permission-store-restclient`.

## Overview

This module acts as a proxy layer between Spring Security OAuth2 authentication and the Entur Baba user/organization management system. It extracts authenticated user information from JWT tokens and retrieves detailed role assignments and user information from the Baba API.

## Features

- **JWT Token Processing**: Extract authenticated user information from OAuth2 JWT tokens
- **Role Assignment Retrieval**: Fetch user role assignments from Baba API
- **User Information Extraction**: Retrieve user profile and contact details
- **Multi-Issuer Support**: Support for Internal, Partner, and legacy RoR authentication issuers
- **Performance Optimization**: Built-in caching (10s TTL) to reduce API load during burst requests
- **Resilient HTTP Calls**: A server error or an unreachable Baba is tried once more, at once; each request to Baba is bounded at 12 seconds
- **Machine-to-Machine Support**: Handle both end-user and M2M client authentication

## Installation

Add the dependency to your `pom.xml`:

```xml
<dependency>
    <groupId>org.entur.ror.helpers</groupId>
    <artifactId>permission-store-proxy</artifactId>
    <version>${rutebanken-helpers.version}</version>
</dependency>
```

## Usage

### Role Assignment Extraction

```java
import org.entur.ror.permission.RemoteBabaRoleAssignmentExtractor;
import org.rutebanken.helper.organisation.RoleAssignmentExtractor;
import org.springframework.web.reactive.function.client.WebClient;

// Create an authorized WebClient. A static header is not replaced after a 401,
// so use an OAuth2 WebClient (AuthorizedWebClientBuilder in the oauth2 module) for a token that is refreshed.
WebClient webClient = WebClient.builder()
    .baseUrl("https://baba-api-url")
    .defaultHeader("Authorization", "Bearer " + token)
    .build();

// Create the role assignment extractor
RoleAssignmentExtractor extractor = new RemoteBabaRoleAssignmentExtractor(
    webClient,
    "https://baba-api-url"
);

// Extract role assignments from authentication
List<RoleAssignment> roles = extractor.getRoleAssignmentsForUser(authentication);
```

### Baba Client (`WebClientBabaClient`)

`WebClientBabaClient` is a `BabaClient` (from `permission-store-core`) on a `WebClient`. The `Remote*` extractors above are built on it: each one asks through the composition below, with the same settings, so a direct use of the client and an extractor give the same answers. Compose it the same way:

```java
BabaClient baba = new CachingBabaClient(
    new RetryingBabaClient(new WebClientBabaClient(webClient, "https://baba-api-url"), 2),
    Duration.ofSeconds(10),  // ttl of an answer
    Duration.ofSeconds(2),   // ttl of a failure
    10_000                   // entries for each question
);

List<RoleAssignment> roles = baba.roleAssignments(AuthenticatedUser.of(jwtAuthenticationToken));
```

- One request for each call, to `<uri>/roleAssignments` or `<uri>/authenticatedUser`. Each request waits at most 12 seconds by default (`WebClientBabaClient(webClient, uri, timeout)` changes it), the token from the WebClient's OAuth2 filter included.
- The WebClient decides the connector and the authorization. Its codecs' `maxInMemorySize` is the limit of an answer as a whole: a larger answer is `BAD_RESPONSE`. The default of Spring is 256 KiB, so raise it when Baba's answers can be larger.
- Role assignments are read leniently about unknown fields: a field that the reader does not know is ignored and the assignment is kept. The other reading rules are those of `BabaWireFormat` (see Behaviour changes).
- `uri` may be relative (such as `/users`): it is resolved against the base URL of the WebClient. A trailing slash on `uri` is dropped.
- The module needs no HTTP connector. The tests use Spring's JDK connector.
- `permission-store-restclient` is the `RestClient` adapter. Both adapters pass the same `BabaClientContract` from `permission-store-core`.

### User Information Extraction

```java
import org.entur.ror.permission.RemoteBabaUserInfoExtractor;
import org.rutebanken.helper.organisation.user.UserInfoExtractor;

// Create the user info extractor
UserInfoExtractor userInfoExtractor = new RemoteBabaUserInfoExtractor(
    webClient,
    "https://baba-api-url"
);

// Get user display information
String preferredName = userInfoExtractor.getPreferredName();
String username = userInfoExtractor.getPreferredUsername();
```

### Working with AuthenticatedUser

```java
import org.entur.ror.permission.AuthenticatedUser;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

// Extract authenticated user from JWT token
AuthenticatedUser user = AuthenticatedUser.of(jwtAuthenticationToken);

// Check user type
if (user.isClient()) {
    // Handle M2M client
}

if (user.isInternal()) {
    // Handle Entur internal user
}

if (user.isPartner()) {
    // Handle external partner user
}

// Access user details
String subject = user.subject();
long orgId = user.organisationId();
```

## Configuration

### Required JWT Claims

Your JWT tokens must include:

- **`sub`** (subject): User or client identifier
- **`iss`** (issuer): Authentication issuer URL
- **`https://entur.io/organisationID`**: Organisation ID (required for Internal/Partner users)

### Supported Issuers

#### Internal (Entur internal machine-to-machine clients)
- Production: `https://internal.entur.org/`
- Staging: `https://internal.staging.entur.org/`
- Development: `https://internal.dev.entur.org/`

#### Partner (External Partners)
- Production: `https://partner.entur.org/`
- Staging: `https://partner.staging.entur.org/`
- Development: `https://partner.dev.entur.org/`

### Baba API Endpoints

The module calls the following Baba API endpoints:

- **POST** `/roleAssignments` - Retrieve user role assignments
- **POST** `/authenticatedUser` - Retrieve user information

## Architecture

### Components

- **`AuthenticatedUser`**: Immutable representation of an authenticated OAuth2 user or M2M client
- **`BabaRoleAssignmentExtractor`**: Abstract base class for role assignment extraction
- **`RemoteBabaRoleAssignmentExtractor`**: Retrieves role assignments via Baba REST API
- **`RemoteBabaUserInfoExtractor`**: Retrieves user information via Baba REST API
- **`WebClientBabaClient`**: `BabaClient` on a `WebClient`, one request per call, status mapped before the body is read. The `Remote*` extractors are built on it
- **`BabaUser`**: Represents user account details from Baba
- **`BabaContactDetails`**: User contact information

### Caching Strategy

Both extractors keep their answers in `CachingBabaClient` (Caffeine):

- **Answer duration**: 10 seconds
- **Failure duration**: 2 seconds; a failure is thrown again to the callers that ask in that time, without a call to Baba
- **Size**: at most 10,000 entries for each question (role assignments, user)
- **Purpose**: Reduce load during burst requests (page refreshes, @PostFilter operations)

### Error Handling

- **Server errors and an unreachable Baba**: tried once more, at once, with no pause; then a `BabaException` (`SERVER_ERROR` or `UNREACHABLE`) is thrown
- **Timeouts**: a `BabaException` (`TIMEOUT`) after at most 12 seconds for each request to Baba, not repeated
- **401**: the request is repeated once; a second refusal is a `BabaException` (`UNAUTHORIZED`)
- **Other 4xx errors**: a `BabaException` (`CLIENT_ERROR`), not repeated; the payload is not logged
- **Invalid Tokens**: Throws `AccessDeniedException`
- **Missing Required Claims**: Throws `IllegalArgumentException`

### Behaviour changes from the previous release

- Each request to Baba is bounded: 12 seconds by default, the token included (it was unbounded).
- A failure is kept for 2 seconds and thrown again.
- 2 attempts without backoff instead of up to 4 with exponential backoff (1 s first).
- A timeout is not repeated.
- An unreachable Baba is now tried once more (it was only a 5xx that was tried again).
- A 401 is repeated once. The OAuth2 filter of `AuthorizedWebClientBuilder` drops the token on a 401; a WebClient built without such a failure handler sends the same token again, costing one wasted request.
- The payload of a 4xx is no longer logged.
- A missing or duplicate user is a `BabaException` (`BAD_RESPONSE`) instead of `IllegalArgumentException`/`IllegalStateException`.
- The cache is bounded to 10 000 entries per question (it was unbounded).
- A user without contact details is named by the username (it was a `NullPointerException`).
- Answers are read by this module's mapper (`BabaWireFormat`), not by the WebClient's codecs. For role assignments, a scalar of the wrong type, a field given twice, a top-level single object and a further JSON value after the answer are `BAD_RESPONSE`; Spring's decoder accepted each of them (a further value added its role assignments to the result). Other text after the answer was refused by Spring too. For `user()`, scalars are still coerced; a field given twice is `BAD_RESPONSE` where Spring's decoder accepted it (last value wins); a further JSON value after the answer is `BAD_RESPONSE` where it made two users (`IllegalStateException` before). Other trailing text was refused by Spring too.
- A role assignment without `r` is now `BAD_RESPONSE` (it was accepted with a null role).
- Unknown fields of a role assignment are still ignored here (the core default would drop the assignment; strict is a separate decision).
- The codecs' `maxInMemorySize` bounds an answer (a larger one is `BAD_RESPONSE`). Before, the limit applied to each element of the array; it now applies to the whole answer.

## Dependencies

This module depends on:

- **organisation**: Role assignment and user info interfaces
- **oauth2-resource-server**: JWT validation and user information helpers
- **Spring WebFlux**: Reactive WebClient for HTTP calls
- **Caffeine**: High-performance caching library, used by `CachingBabaClient` in `permission-store-core`
- **Spring Security OAuth2**: JWT token processing

## Development

### Building

```bash
mvn clean install
```

### Running Tests

```bash
mvn test
```

## Migration Notes

This module is undergoing migration to a new permission store architecture. Current migration items:

- Removal of legacy `permissions` JWT claim
- Removal of legacy `preferred_username` JWT claim
- Deprecation of RoR issuer support

## License

Licensed under the EUPL, Version 1.2 or later. See [LICENSE](https://joinup.ec.europa.eu/software/page/eupl) for details.

## Support

For issues and questions, please refer to the [rutebanken-helpers](https://github.com/entur/rutebanken-helpers) repository.

## Related Modules

- **[organisation](../organisation/README.md)**: Core organization and role assignment interfaces
- **[oauth2-resource-server](../oauth2-resource-server/README.md)**: JWT validation and user information helpers

---

[Back to root](../README.md)
