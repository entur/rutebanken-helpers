# permission-store-core

Transport-free part of the Baba integration. Package `org.entur.ror.permission` is shared with `permission-store-proxy` (no `module-info`, so this is fine on the classpath; core and proxy as automatic modules on the module path would be a split package).

- Depends on `organisation`, `oauth2-resource-server`, Caffeine, Jackson and slf4j. Do not add webflux, Reactor, Netty, the OAuth2 client or an HTTP client here (check with `mvn dependency:list`).
- `AuthenticatedUser` has a package-private constructor and claim constants; its test lives in this module for that reason.

## Key components

- `BabaClient`, `BabaException`: the transport interface and the kinds of failure. A transport does one request, bounds its own wait (the body included) and owns its token; on a 401 it drops the token and throws `UNAUTHORIZED`.
- `RetryingBabaClient`: the retry policy. Server error and unreachable are tried again up to N calls in all (a timeout is not: it has used the whole wait); `UNAUTHORIZED` is tried once more without using up an attempt; an interrupted thread is never tried again.
- `CachingBabaClient`: shared lookup and failure cache over Caffeine's `AsyncCache`. The Baba call is made outside the cache's lock, so a slow call holds up only callers that ask about the same user. A bug (not a `BabaException`) is not kept.
- The module publishes a test-jar with `BabaClientContract`, the behaviour tests that every `BabaClient` adapter extends (`<type>test-jar</type>`, test scope).
- `BabaWireFormat`: request body and reading of the answers. Role assignments are read strictly (a wrong scalar type, a duplicated field, text after the answer or a single object is `BAD_RESPONSE`); a user's scalars are coerced, but a duplicated field or text after the answer is `BAD_RESPONSE`. Logs field names only, never values.
- Both adapters run `BabaClientContract`: `RestClientBabaClientTest` (restclient) and `WebClientBabaClientTest` (proxy).
- `ClientBaba*Extractor`: `RoleAssignmentExtractor` and `UserInfoExtractor` over a `BabaClient`.
- `BabaClients`: `standard(transport)` is `Caching(Retrying(transport, 2), 10 s, 2 s, 10_000)`; `DEFAULT_TIMEOUT` (12 s) and `withoutTrailingSlashes` are used by both adapters. `BabaException.forStatus` maps a status that is not a success to a kind, for both adapters: an adapter must not map statuses itself.
