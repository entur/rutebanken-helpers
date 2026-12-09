# permission-store-core

Transport-free part of the Baba integration. Package `org.entur.ror.permission` is shared with `permission-store-proxy` (no `module-info`, so this is fine).

- Depends on `organisation` and `oauth2-resource-server` only. Do not add webflux, Reactor, Netty, the OAuth2 client or an HTTP client here (check with `mvn dependency:list`).
- `AuthenticatedUser` has a package-private constructor and claim constants; its test lives in this module for that reason.
