# permission-store-restclient

A `BabaClient` on Spring's `RestClient`, for a service that does not want webflux.

- Dependencies: `permission-store-core` and `spring-web`. No webflux, Reactor, Netty or OAuth2 client: check with `mvn dependency:list`.
- `RestClientBabaClient`: one request for each call, the status mapped to a `BabaException` kind before the body is read, a body read up to 8 MiB. It does not retry or cache; compose `Caching(Retrying(transport))` from the core.
- `BabaTokenSupplier`: the token of the service for calling Baba. The adapter calls `invalidate(refused)` on a 401.
- `BabaJson` (core) reads the answers and writes the request.
- The exchange must stay bounded, the body included. The read timeout of `JdkClientHttpRequestFactory` does it; `aBodyThatStallsAfterTheHeadersIsBounded` is the test that keeps it true. Spring closes the body at the deadline without an `HttpTimeoutException`, so the adapter reports a body failure at or after the deadline as `TIMEOUT`.
- On an interrupt the flag must stay set: `RetryingBabaClient` and `CachingBabaClient` rely on it. The JDK 17 body stream swallows an interrupt of the reading thread and reads on, with the flag cleared, so the body is read on a worker thread (`READERS`) and the caller waits for it. Run the tests on JDK 17 as well as the newest: `aCallerInterruptedWhileReadingTheBodyKeepsTheFlag` and `anInterruptDuringTheBodyIsNotRepeatedAndNotKept` fail there without the worker.
- No token, claim or body text in a message or a cause, and no value in a log line: the only text of an answer that is logged is the names of unknown fields in a role assignment (`BabaJson`, sanitised and capped). The body of a request is sent as bytes so Spring does not log it.
