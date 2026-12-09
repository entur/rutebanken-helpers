# permission-store-restclient

A Baba client on Spring's `RestClient` (`spring-web`): no webflux, Reactor, Netty or OAuth2 client. Implements `BabaClient` from `permission-store-core`.

```java
BabaTokenSupplier tokens = new MyTokenSupplier(); // the token of this service for calling Baba, and how to drop a refused one
BabaClient transport = new RestClientBabaClient("https://baba.example.org/services/organisations/users", tokens);
BabaClient baba = new CachingBabaClient(new RetryingBabaClient(transport, 2), Duration.ofSeconds(10), Duration.ofSeconds(2), 10_000);

RoleAssignmentExtractor roles = new ClientBabaRoleAssignmentExtractor(baba);
UserInfoExtractor names = new ClientBabaUserInfoExtractor(baba);
```

Behaviour:

- The base URL ends in `/users`: the adapter posts to `<base>/roleAssignments` and `<base>/authenticatedUser`. The client is made with a base URL that is an http or https URL, and a token supplier; anything else is an `IllegalArgumentException` or `NullPointerException` at once, not on the first call.
- A call waits at most `timeout` (default 12 s) for everything: `token()`, the connect, the headers and the body. After that the caller is released with `Kind.TIMEOUT`; a test with a server that stalls after the headers, and one with a token supplier that does not return, keep this true. The call runs on a worker thread of the client and the caller waits for it, so the token supplier is called on that worker and must not depend on the caller's thread (a security context, say), and an interrupt of the caller ends the wait with its flag set, on every Java version. A worker that has been given up is interrupted and ends when the read timeout (a second longer than `timeout`) closes the body; one stuck in `token()` is held until that returns. For a token from Spring Security, use `AuthorizedClientServiceOAuth2AuthorizedClientManager`, which does not read the request; the web `DefaultOAuth2AuthorizedClientManager` takes its attributes from the current `HttpServletRequest` and does not work on another thread.
- Baba itself waits for the Permission Store with three retries from 1 s (backoff and jitter, 4 s to 10.5 s of waiting in all, measured on Reactor 3.8) before it falls back to its own database for a person it has not cached. The default of 12 s lets that finish. With a shorter `timeout`, a person's roles come back as `Kind.TIMEOUT` (kept for `failureTtl`) while the Permission Store is down, instead of from the fallback. If a caller cannot wait that long, give the client a shorter `timeout` and accept that. A timeout is not repeated by `RetryingBabaClient`, so one call waits about `timeout` for a stalled Baba; a server error or a broken connection followed by a stall can take two, and the 401 repeat one more.
- One request for each call; the client does not repeat anything. A 401 means Baba refused the token: `BabaTokenSupplier.invalidate` is called and `BabaException.Kind.UNAUTHORIZED` is thrown. An implementation of `invalidate` must drop the refused token; otherwise the repeat after a 401 uses the same token again. The status is decided before the body is read, so a refused token is dropped even when the body of the 401 stalls. Wrap the client in `RetryingBabaClient` (core) to try again: it repeats a server error and a broken connection (not a timeout), and sends the request once more after an `UNAUTHORIZED`, with the next token.
- A repeat is made at once, with no pause, and the last failure is kept for `failureTtl`: a fault of a few seconds is longer than the repeat.
- While Baba refuses the token of this service, each user costs a 401, one `invalidate`, a repeat and a second 401, which is `UNAUTHORIZED`; every `invalidate` can make the supplier fetch a new token. This is bounded by `failureTtl` for each user, and it is a misconfiguration, but expect as many token fetches as users in that window.
- The answer is read by `BabaWireFormat` (core): a JSON array of role assignments, and one JSON object (or a list of one) for a user, at most 8 MiB, whatever the `Content-Type` says. An empty body is an error, except a 204 for role assignments, which says there are none. A stream of objects, one on each line, is not an answer.
- A role assignment with a field other than `r`, `o`, `z`, `e` grants nothing and is logged (field names only). The `permission-store-proxy` adapter ignores unknown fields instead.
- No message carries a token, the claims of the user or the body of an answer.
- Answers are not kept: wrap the client in `CachingBabaClient`.
- The behaviour tests of this client are the core's `BabaClientContract`, which the WebClient adapter (`permission-store-proxy`) runs as well. The two adapters differ in three ways: the unknown-field treatment of a role assignment (dropped here, ignored in the proxy), the size of an answer (at most 8 MiB here; in the proxy, the codecs' `maxInMemorySize` of the WebClient, 256 KiB by default), and the base URL (this client refuses one that is not an http or https URL at construction; the proxy accepts a relative `uri` that resolves against the WebClient's base URL).
