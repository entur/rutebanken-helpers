# permission-store-core

The Baba types and the extension point, with no HTTP client: no webflux, Reactor or Netty.

- `AuthenticatedUser`, `BabaUser`, `BabaContactDetails`: what Baba is asked about and what it answers.
- `BabaRoleAssignmentExtractor`: a `RoleAssignmentExtractor` for a `JwtAuthenticationToken`; subclasses supply the lookup.

## Transport and caching

- `BabaClient`: the two questions put to Baba (role assignments, user). A failure is a `BabaException` with a `Kind` (unauthorized, client error, server error, timeout, unreachable, bad response).
- `RetryingBabaClient`: a server error and an unreachable Baba are tried again, up to `attempts` calls in all. A timeout is not: the call has waited as long as the transport allows. `UNAUTHORIZED` (the transport has dropped its token) is tried once more without using up an attempt. An interrupted thread is never tried again.
- `CachingBabaClient`: callers that ask about one user at once share one call. An answer is kept for `ttl` and a `BabaException` for `failureTtl` (short), and is thrown again. Neither may be longer than a day.
- `BabaWireFormat`: the body of a request and the reading of the answers. A role assignment with a field that `RoleAssignment` does not model fails the whole answer (an unknown field may restrict the role, so reading around it could grant too much). A user is read leniently.
- `ClientBabaRoleAssignmentExtractor`, `ClientBabaUserInfoExtractor`: the Spring-facing extractors over a `BabaClient`.

```java
BabaClient baba = new CachingBabaClient(new RetryingBabaClient(transport, 2), Duration.ofSeconds(10), Duration.ofSeconds(2), 10_000);
RoleAssignmentExtractor extractor = new ClientBabaRoleAssignmentExtractor(baba);
```

`permission-store-restclient` is a transport on Spring's `RestClient`; `permission-store-proxy` keeps the `WebClient` one.
