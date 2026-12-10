# permission-store-core

Transport-free part of the Baba integration. Package `org.entur.ror.permission` is shared with `permission-store-proxy` (no `module-info`, so this is fine).

- Depends on `organisation`, `oauth2-resource-server`, Caffeine and Jackson only. Do not add webflux, Reactor, Netty, the OAuth2 client or an HTTP client here (check with `mvn dependency:list`).
- A transport (`BabaClient`) does one request, bounds its own wait (the body included) and owns its token; on a 401 it drops the token and throws `UNAUTHORIZED`. `RetryingBabaClient` and `CachingBabaClient` compose over any transport; `CachingBabaClient` makes the Baba call outside Caffeine's lock, so a slow call holds up only callers that ask about the same user: keep it that way.
- `BabaWireFormat` reads role assignments strictly on purpose (see its Javadoc). It must not put the body of an answer in a message or a log line.
- `AuthenticatedUser` has a package-private constructor and claim constants; its test lives in this module for that reason.
