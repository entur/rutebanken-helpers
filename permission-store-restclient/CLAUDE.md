# permission-store-restclient

A `BabaClient` on Spring's `RestClient`, for a service that does not want webflux.

- Dependencies: `permission-store-core` and `spring-web`. No webflux, Reactor, Netty or OAuth2 client: check with `mvn dependency:list`.
- A call must stay bounded, `token()` and the body included. The whole call runs on a worker and the caller waits with `Future.get(timeout)`; the JDK factory's read timeout (a second longer) only ends a worker that was given up. Do not read the body on the caller's thread: the JDK 17 body stream swallows an interrupt, and the caller could not be released.
- On an interrupt the flag must stay set: `RetryingBabaClient` and `CachingBabaClient` rely on it. Run the tests on JDK 17 as well as the newest.
- No token, claim or body text in a message or a cause.
