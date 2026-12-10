# permission-store-core

Transport-free part of the Baba integration. Package `org.entur.ror.permission` is shared with `permission-store-proxy` (no `module-info`, so this is fine on the classpath; core and proxy as automatic modules on the module path would be a split package).

- Depends on `organisation`, `oauth2-resource-server`, Caffeine, Jackson and slf4j. Do not add webflux, Reactor, Netty, the OAuth2 client or an HTTP client here (check with `mvn dependency:list`).
- `AuthenticatedUser` has a package-private constructor and claim constants; its test lives in this module for that reason.

## Key components

Each class's Javadoc says what it does; README.md has the behaviour for users. What to keep in mind:

- `BabaClient`, `BabaException`: a transport does one request, bounds its own wait (the body included) and owns its token; on a 401 it drops the token and throws `UNAUTHORIZED`. An adapter must not map statuses itself: use `BabaException.forStatus`.
- `RetryingBabaClient` and `CachingBabaClient` compose over any transport: use `BabaClients.standard(transport)`. `CachingBabaClient` makes the Baba call outside Caffeine's lock; keep it that way.
- `BabaWireFormat` reads the answers (`BabaAnswer` is what an adapter hands over). It logs field names only, never values.
- `Causes` walks a cause chain; the adapters use it to tell a timeout from a refused connection.
- The module publishes a test-jar with `BabaClientContract`, which every adapter's test extends (`<type>test-jar</type>`, test scope).
