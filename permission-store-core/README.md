# permission-store-core

The Baba types and the extension point, with no HTTP client: no webflux, Reactor or Netty.

- `AuthenticatedUser`, `BabaUser`, `BabaContactDetails`: what Baba is asked about and what it answers.
- `BabaRoleAssignmentExtractor`: a `RoleAssignmentExtractor` for a `JwtAuthenticationToken`; subclasses supply the lookup.

`permission-store-restclient` is a `BabaClient` on Spring's `RestClient`. `permission-store-proxy` is the `WebClient` adapter: its `RemoteBaba*` extractors are the `ClientBaba*` extractors below, over a `BabaClient` on that WebClient.

## Transport and caching

- `BabaClient`: the two questions put to Baba (role assignments, user). A failure is a `BabaException` with a `Kind` (unauthorized, client error, server error, timeout, unreachable, bad response).
- `RetryingBabaClient`: wraps any `BabaClient`. A server error and an unreachable Baba are tried again, up to `attempts` calls in all. A timeout is not: the call has waited as long as the transport allows. `UNAUTHORIZED` (the transport has dropped its token) is tried once more without using up an attempt. Other failures are not tried again. The total wait is up to `attempts` times the timeout of the transport, plus one more for the free 401 repeat; a stall is one timeout.
- `BabaWireFormat`: the body of a request and the reading of the answers. A role assignment answer is a JSON array, read strictly: a scalar of the wrong type, a field given twice, text after the answer or a single object instead of an array is `BAD_RESPONSE`. A user answer is one JSON object, or a list of one: its scalars are coerced, and a field given twice or text after the answer is `BAD_RESPONSE`. A role assignment with a field other than `r`, `o`, `z`, `e` grants nothing and is logged by field name.
- `CachingBabaClient`: wraps any `BabaClient`. Callers that ask about one user at once share one call. An answer is kept for `ttl` and a `BabaException` for `failureTtl` (short), and is thrown again. An answer is not used after its time has run out.
- `BabaClients`: the usual composition `standard(transport)`, the default bound of a call (`DEFAULT_TIMEOUT`, 12 s) and `withoutTrailingSlashes`, which both adapters share. `BabaException.forStatus(status)` is the kind and message of a status that is not a success, for both adapters too.
- `ClientBabaRoleAssignmentExtractor`, `ClientBabaUserInfoExtractor`: the Spring-facing extractors over a `BabaClient`. The user-info extractor names a user without contact details by the username; the proxy's `RemoteBabaUserInfoExtractor` does the same, as it is built on this class.

The module publishes a test-jar with `BabaClientContract`, the behaviour tests that every `BabaClient` adapter extends. Both adapters run it: `permission-store-restclient` (`RestClientBabaClientTest`) and `permission-store-proxy` (`WebClientBabaClientTest`, and its Netty variant).

```java
BabaClient baba = BabaClients.standard(transport); // Caching(Retrying(transport, 2)): answers 10 s, failures 2 s, 10 000 entries
RoleAssignmentExtractor extractor = new ClientBabaRoleAssignmentExtractor(baba);
```
