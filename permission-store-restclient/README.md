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
- Each request waits at most `timeout` (default 3 s), not counting `token()`; through `RetryingBabaClient` the total is up to `attempts` times `timeout`, plus one more for the 401 repeat. The body is included: the read timeout of the JDK request factory is a deadline from the send, and a test with a server that stalls after the headers keeps this true. A failure while reading the body at or after the deadline is `Kind.TIMEOUT`. The body is read on a worker thread that the caller waits for, so an interrupt of the caller ends the wait with its flag set on every Java version.
- Baba itself waits for the Permission Store with three retries from 1 s (with backoff and jitter, 4 s to 10.5 s of waiting in all, measured on Reactor 3.8) before it falls back to its own database for a person it has not cached. The default of 3 s is shorter than that, so while the Permission Store is down a person's roles come back as `Kind.TIMEOUT` (kept for `failureTtl`) instead of from the fallback. If that matters for your users, give the client a `timeout` of about 12 s and size the retry and the caller's own deadline for it.
- One request for each call; the client does not repeat anything. A 401 means Baba refused the token: `BabaTokenSupplier.invalidate` is called and `BabaException.Kind.UNAUTHORIZED` is thrown. An implementation of `invalidate` must drop the refused token; otherwise the repeat after a 401 uses the same token again. The status is decided before the body is read, so a refused token is dropped even when the body of the 401 stalls. Wrap the client in `RetryingBabaClient` (core) to try again: it repeats a server error, a timeout and a broken connection, and sends the request once more after an `UNAUTHORIZED`, with the next token.
- A repeat is made at once, with no pause, and the last failure is kept for `failureTtl`: a fault of a few seconds is longer than the repeat.
- While Baba refuses the token of this service, each user costs a 401, one `invalidate`, a repeat and a second 401, which is `UNAUTHORIZED`; every `invalidate` can make the supplier fetch a new token. This is bounded by `failureTtl` for each user, and it is a misconfiguration, but expect as many token fetches as users in that window.
- The answer is read by `BabaJson` (core): a JSON array or one object per line, at most 8 MiB. An empty body is an error except for a 204 and an empty stream of objects.
- A role assignment with a field other than `r`, `o`, `z`, `e` grants nothing and is logged (field names only). The `permission-store-proxy` adapter ignores unknown fields instead.
- No message carries a token, the claims of the user or the body of an answer.
- Answers are not kept: wrap the client in `CachingBabaClient`.
