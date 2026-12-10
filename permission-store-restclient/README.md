# permission-store-restclient

A Baba client on Spring's `RestClient` (`spring-web`): no webflux, Reactor, Netty or OAuth2 client. It is a `BabaClient` from `permission-store-core`.

```java
BabaTokenSupplier tokens = new MyTokenSupplier(); // the token of this service for calling Baba, and how to drop a refused one
BabaClient transport = new RestClientBabaClient("https://baba.example.org/services/organisations/users", tokens);
BabaClient baba = new CachingBabaClient(new RetryingBabaClient(transport, 2), Duration.ofSeconds(10), Duration.ofSeconds(2), 10_000);

RoleAssignmentExtractor roles = new ClientBabaRoleAssignmentExtractor(baba);
UserInfoExtractor names = new ClientBabaUserInfoExtractor(baba);
```

The base URL ends in `/users`: Baba serves `roleAssignments` and `authenticatedUser` under it.

- One request for each call; the client does not repeat or keep anything. A call waits at most `timeout` (default 12 s) for everything: the token, the connect, the headers and the body. A call that takes longer is `Kind.TIMEOUT`, and the caller is released at once.
- Baba itself waits for the Permission Store with three retries from 1 s (4 s to 10.5 s in all) before it falls back to its own database, so a shorter `timeout` turns a Permission Store outage into `TIMEOUT` for person users instead of the fallback.
- A 401 means Baba refused the token: `BabaTokenSupplier.invalidate` is called and `UNAUTHORIZED` is thrown. An implementation must drop the refused token, or the repeat from `RetryingBabaClient` uses it again. The status is decided before the body is read, so a refused token is dropped even when the body stalls.
- The call runs on a worker thread of the client, so `BabaTokenSupplier.token()` must not depend on the caller's thread (a security context, say). On Java 17 the body stream swallows an interrupt of the thread that reads, which is why the caller waits for the worker instead of reading itself: an interrupt ends the wait with the flag set again, on every Java version.
- No token, claim or body text is put in the message or cause of a failure.
