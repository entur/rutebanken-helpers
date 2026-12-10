# permission-store-restclient

A `BabaClient` on Spring's `RestClient`, for a service that does not want webflux.

- Dependencies: `permission-store-core` and `spring-web`. No webflux, Reactor, Netty or OAuth2 client: check with `mvn dependency:list`.
- `RestClientBabaClient`: one request for each call, the status mapped to a `BabaException` kind before the body is read, a body read up to 8 MiB. It does not retry or cache; compose `BabaClients.standard(transport)` from the core.
- `BabaTokenSupplier`: the token of the service for calling Baba. The adapter calls `invalidate(refused)` on a 401.
- `BabaWireFormat` (core) reads the answers and writes the request. Role assignments are read strictly, and an unknown field drops the assignment (the default of `BabaWireFormat`).
- `RestClientBabaClientTest` extends the core's `BabaClientContract`, which the WebClient adapter of `permission-store-proxy` also runs.
- A call must stay bounded, `token()` and the body included. The whole call runs on a worker (`CALLS`) and the caller waits with `Future.get(timeout)`; that wait is what makes `TIMEOUT`. The read timeout of `JdkClientHttpRequestFactory` is `timeout` plus a second and only ends a worker that was given up. `aBodyThatStallsAfterTheHeadersIsBounded` and `aTokenThatTakesTooLongIsATimeoutAndNothingIsSent` keep it true. The token supplier is called on the worker.
- On an interrupt the flag must stay set: `RetryingBabaClient` and `CachingBabaClient` rely on it. The JDK 17 body stream swallows an interrupt of the reading thread and reads on, with the flag cleared, so the caller does not read: it waits for the worker. Run the tests on JDK 17 as well as the newest: `aCallerInterruptedWhileReadingTheBodyKeepsTheFlag` and `anInterruptDuringTheBodyIsNotRepeatedAndNotKept` fail there without the worker.
- No token, claim or body text in a message or a cause, and no value in a log line: the only text of an answer that is logged is the names of unknown fields in a role assignment (`BabaWireFormat`, sanitised and capped). The body of a request is sent as bytes so Spring does not log it.
