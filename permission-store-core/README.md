# permission-store-core

The Baba types and the extension point, with no HTTP client: no webflux, Reactor or Netty.

- `AuthenticatedUser`, `BabaUser`, `BabaContactDetails`: what Baba is asked about and what it answers.
- `BabaRoleAssignmentExtractor`: a `RoleAssignmentExtractor` for a `JwtAuthenticationToken`; subclasses supply the lookup.

`permission-store-restclient` is a `BabaClient` on Spring's `RestClient`. `permission-store-proxy` (WebClient) keeps its own `RemoteBaba*` extractors.

## Transport and caching

- `BabaClient`: the two questions put to Baba (role assignments, user). A failure is a `BabaException` with a `Kind` (unauthorized, client error, server error, timeout, unreachable, bad response).
- `RetryingBabaClient`: wraps any `BabaClient`. A server error and an unreachable Baba are tried again, up to `attempts` calls in all. A timeout is not: the call has waited as long as the transport allows. `UNAUTHORIZED` (the transport has dropped its token) is tried once more without using up an attempt. Other failures are not tried again. The total wait is up to `attempts` times the timeout of the transport, plus one more for the free 401 repeat; a stall is one timeout.
- `BabaWireFormat`: the body of a request and a strict reading of the answers (a JSON array of role assignments; one JSON object, or a list of one, for a user). A role assignment with a field other than `r`, `o`, `z`, `e` grants nothing and is logged by field name.
- `CachingBabaClient`: wraps any `BabaClient`. Callers that ask about one user at once share one call. An answer is kept for `ttl` and a `BabaException` for `failureTtl` (short), and is thrown again. An answer is not used after its time has run out.
- `ClientBabaRoleAssignmentExtractor`, `ClientBabaUserInfoExtractor`: the Spring-facing extractors over a `BabaClient`. The user-info extractor names a user without contact details by the username; the proxy extractor throws in that case.

The module publishes a test-jar with `BabaClientContract`, the behaviour tests that every `BabaClient` adapter extends.

```java
BabaClient baba = new CachingBabaClient(new RetryingBabaClient(transport, 2), Duration.ofSeconds(10), Duration.ofSeconds(2), 10_000);
RoleAssignmentExtractor extractor = new ClientBabaRoleAssignmentExtractor(baba);
```
