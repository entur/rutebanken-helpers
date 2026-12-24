# permission-store-core

The Baba types and the extension point, with no HTTP client: no webflux, Reactor or Netty.

- `AuthenticatedUser`, `BabaUser`, `BabaContactDetails`: what Baba is asked about and what it answers.
- `BabaRoleAssignmentExtractor`: a `RoleAssignmentExtractor` for a `JwtAuthenticationToken`; subclasses supply the lookup.

Use `permission-store-proxy` (WebClient) for a transport.
