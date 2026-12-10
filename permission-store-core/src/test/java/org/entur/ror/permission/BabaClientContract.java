package org.entur.ror.permission;

import static org.entur.ror.permission.StubBaba.reply;
import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.entur.ror.permission.BabaException.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.slf4j.LoggerFactory;

/**
 * The behaviour that every {@link BabaClient} over HTTP has, whatever the transport: the answers, the status mapping, the
 * bounds of a call, the interrupts of the caller, and the composition with {@link RetryingBabaClient} and
 * {@link CachingBabaClient}. An adapter's tests extend this class and implement the two hooks; the adapter keeps its own
 * tests for what is not in here.
 * <p>
 * The client that the hooks build is asked against a {@link StubBaba}. The stub answers what a test queued, and remembers
 * each request, so the tests can check the path, the claims and the Authorization header of each request.
 */
public abstract class BabaClientContract {

  protected static final String ROLES = "[{\"r\":\"viewer\",\"o\":\"RB\"}]";
  protected static final AuthenticatedUser USER =
    new AuthenticatedUser.AuthenticatedUserBuilder()
      .withSubject("subject-1")
      .withIssuer("https://example.org/")
      .build();

  private static final String SECRET_BODY = "body-marker-77c2e1";

  /** What a call gave back when the caller was interrupted: the failure, whether the flag is still set, and the time. */
  protected record Interrupted(
    BabaException failure,
    boolean flagKept,
    long tookMillis
  ) {}

  protected StubBaba baba;

  /**
   * A client for the base URL and the timeout. Its token source must hand out a new token after Baba refuses the
   * current one (a 401), so that {@link #authorizationAfter(int)} tells the header of each request.
   */
  protected abstract BabaClient client(String baseUrl, Duration timeout);

  /** The Authorization header that the client sends after {@code refusals} refusals by Baba, for example {@code Bearer t2}. */
  protected abstract String authorizationAfter(int refusals);

  @BeforeEach
  void startBaba() throws Exception {
    baba = new StubBaba();
  }

  @AfterEach
  void stopBaba() {
    Thread.interrupted();
    baba.close();
  }

  /** A client with the timeout that the tests of the contract use for a call that is answered at once. */
  protected final BabaClient client() {
    return client(baba.baseUrl() + "/", Duration.ofMillis(500));
  }

  /** A retrying client with two attempts, under a cache that keeps answers and failures for 30 s. */
  protected static CachingBabaClient retriedAndCached(BabaClient client) {
    return new CachingBabaClient(
      new RetryingBabaClient(client, 2),
      Duration.ofSeconds(30),
      Duration.ofSeconds(30),
      10
    );
  }

  protected final BabaException failure(BabaClient client) {
    return assertThrows(
      BabaException.class,
      () -> client.roleAssignments(USER)
    );
  }

  protected final BabaException failureWithin(long millis, BabaClient client) {
    long start = System.nanoTime();
    BabaException e = failure(client);
    long took = Duration.ofNanos(System.nanoTime() - start).toMillis();
    assertTrue(took < millis, "took " + took + " ms, kind " + e.kind());
    return e;
  }

  /** Fails if the failure, or any cause of it, carries the subject, one of the given secrets, or a token that the stub has seen. */
  protected final void assertNoSecrets(Throwable failure, String... secrets) {
    List<String> secretsOfThisTest = new ArrayList<>(List.of(secrets));
    secretsOfThisTest.add(SECRET_BODY);
    for (StubBaba.Seen seen : baba.seen) {
      if (seen.authorization() != null) {
        secretsOfThisTest.add(tokenOf(seen));
      }
    }
    for (Throwable t = failure; t != null; t = t.getCause()) {
      String[] texts = { String.valueOf(t), String.valueOf(t.getMessage()) };
      for (String text : texts) {
        assertFalse(text.contains("subject-1"), text);
        for (String secret : secretsOfThisTest) {
          assertFalse(text.contains(secret), text);
        }
      }
    }
  }

  private static String tokenOf(StubBaba.Seen seen) {
    return seen.authorization().substring("Bearer ".length());
  }

  /** The events so far. A connector's threads may still log while the test reads, so the copy is taken under the appender's lock. */
  protected static List<ILoggingEvent> snapshot(
    ListAppender<ILoggingEvent> appender
  ) {
    synchronized (appender) {
      return new ArrayList<>(appender.list);
    }
  }

  /** The text of a log event with the messages of its exception chain. */
  protected static String text(ILoggingEvent event) {
    StringBuilder text = new StringBuilder(event.getFormattedMessage());
    for (
      IThrowableProxy t = event.getThrowableProxy();
      t != null;
      t = t.getCause()
    ) {
      text
        .append(' ')
        .append(t.getClassName())
        .append(' ')
        .append(t.getMessage());
    }
    return text.toString();
  }

  /**
   * Interrupts this thread once the stub has seen a request and 300 ms more, then runs the call, which must throw a
   * {@link BabaException}. The flag is read after the call and then cleared.
   */
  protected final Interrupted interruptedAfterTheRequest(Executable call)
    throws Exception {
    Thread caller = Thread.currentThread();
    Thread interrupter = new Thread(() -> {
      try {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (baba.seen.isEmpty() && System.nanoTime() < deadline) {
          Thread.sleep(10);
        }
        Thread.sleep(300);
      } catch (InterruptedException e) {
        return;
      }
      caller.interrupt();
    });
    interrupter.setDaemon(true);
    interrupter.start();

    long start = System.nanoTime();
    BabaException e;
    boolean flag;
    try {
      e = assertThrows(BabaException.class, call);
      flag = Thread.currentThread().isInterrupted();
    } finally {
      interrupter.interrupt();
      Thread.interrupted();
      interrupter.join(1000);
    }
    long took = Duration.ofNanos(System.nanoTime() - start).toMillis();
    return new Interrupted(e, flag, took);
  }

  private void interruptedWhileWaiting(StubBaba.Reply reply) throws Exception {
    baba.then(reply);
    BabaClient client = client(baba.baseUrl(), Duration.ofSeconds(20));

    Interrupted result = interruptedAfterTheRequest(() ->
      client.roleAssignments(USER)
    );

    assertEquals(Kind.UNREACHABLE, result.failure().kind());
    assertTrue(
      result.flagKept(),
      "the interrupt flag is lost, kind " + result.failure().kind()
    );
    assertTrue(
      result.tookMillis() < 5_000,
      "took " + result.tookMillis() + " ms"
    );
    assertNoSecrets(result.failure());
  }

  @Test
  void asksWithTheTokenOfThisServiceAndTheClaimsOfTheUser() {
    baba.then(reply(200, "application/json", ROLES));

    List<RoleAssignment> roles = client().roleAssignments(USER);

    assertEquals("viewer", roles.get(0).r);
    StubBaba.Seen seen = baba.seen.get(0);
    assertEquals("/roleAssignments", seen.path());
    assertEquals(authorizationAfter(0), seen.authorization());
    assertTrue(seen.contentType().startsWith("application/json"));
    assertTrue(seen.body().contains("\"subject\":\"subject-1\""), seen.body());
    assertTrue(
      seen.body().contains("\"issuer\":\"https://example.org/\""),
      seen.body()
    );
  }

  /**
   * A refusal, a server error and a redirect are answered by one request: the client does not repeat them here, and
   * does not follow the redirect.
   */
  @Test
  void aStatusThatIsNotRepeatedHereIsAnsweredByOneRequest() {
    assertOneRequestAnswers(
      reply(401, "application/json", ""),
      Kind.UNAUTHORIZED,
      401
    );
    assertOneRequestAnswers(
      reply(503, "application/json", ""),
      Kind.SERVER_ERROR,
      503
    );
    assertOneRequestAnswers(
      exchange -> {
        exchange.getResponseHeaders().add("Location", "/elsewhere");
        exchange.sendResponseHeaders(302, -1);
      },
      Kind.BAD_RESPONSE,
      302
    );
  }

  private void assertOneRequestAnswers(
    StubBaba.Reply answer,
    Kind kind,
    int status
  ) {
    int requestsBefore = baba.seen.size();
    baba.then(answer);

    BabaException e = failure(client());

    assertEquals(kind, e.kind(), "status " + status);
    assertEquals(status, e.status().orElseThrow());
    assertEquals(requestsBefore + 1, baba.seen.size());
  }

  @Test
  void withTheRetryOfTheCoreARefusedTokenIsReplacedAndTheRequestRepeated() {
    baba
      .then(reply(401, "application/json", ""))
      .then(reply(200, "application/json", ROLES));

    List<RoleAssignment> roles = new RetryingBabaClient(client(), 1)
      .roleAssignments(USER);

    assertEquals(1, roles.size());
    assertEquals(
      List.of(authorizationAfter(0), authorizationAfter(1)),
      baba.seen.stream().map(StubBaba.Seen::authorization).toList()
    );
  }

  @Test
  void anotherClientErrorHidesWhatIsSecret() {
    baba.then(exchange -> {
      String sent = baba.seen.get(baba.seen.size() - 1).authorization();
      reply(
        400,
        "application/json",
        "{\"detail\":\"echo subject-1 " + sent + "\"}"
      )
        .send(exchange);
    });

    BabaException e = failure(client());

    assertEquals(Kind.CLIENT_ERROR, e.kind());
    assertEquals(400, e.status().orElseThrow());
    assertFalse(e.getMessage().contains("subject-1"));
    assertFalse(e.getMessage().contains(tokenOf(baba.seen.get(0))));
  }

  /** A body that stalls after the headers, and no answer at all, are both a timeout within the bound. */
  @Test
  void aStalledAnswerIsATimeoutWithinTheBound() {
    for (StubBaba.Reply stall : List.of(
      StubBaba.stalledAfterHeaders(10_000),
      StubBaba.silent(10_000)
    )) {
      baba.then(stall);

      long start = System.nanoTime();
      BabaException e = assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> failure(client())
      );
      long took = Duration.ofNanos(System.nanoTime() - start).toMillis();

      assertEquals(Kind.TIMEOUT, e.kind());
      assertTrue(took < 3_000, "took " + took + " ms");
    }
  }

  @Test
  void aBabaThatIsNotThereIsUnreachable() throws Exception {
    int port;
    try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    BabaClient client = client(
      "http://127.0.0.1:" + port,
      Duration.ofMillis(500)
    );

    assertEquals(Kind.UNREACHABLE, failure(client).kind());
  }

  @Test
  void noBodyIsNotAnAnswerButA204IsNothing() {
    baba
      .then(reply(200, "application/json", ""))
      .then(reply(204, "application/json", ""));
    BabaClient client = client();

    assertEquals(Kind.BAD_RESPONSE, failure(client).kind());
    assertEquals(List.of(), client.roleAssignments(USER));
  }

  @Test
  void aUser() {
    baba.then(
      reply(
        200,
        "application/json",
        "[{\"username\":\"kari\",\"isClient\":false}]"
      )
    );

    assertEquals("kari", client().user(USER).username);
    assertEquals("/authenticatedUser", baba.seen.get(0).path());
  }

  /** An empty list is no user, and a 204 is not a user even though it is not an error. */
  @Test
  void noUserIsABadResponse() {
    for (StubBaba.Reply answer : List.of(
      reply(200, "application/json", "[]"),
      reply(204, "application/json", "")
    )) {
      baba.then(answer);

      BabaException e = assertThrows(
        BabaException.class,
        () -> client().user(USER)
      );
      assertEquals(Kind.BAD_RESPONSE, e.kind());
    }
  }

  @Test
  void neitherTheClaimsNorTheBodyOfAnAnswerAreInAFailureOrALogLine() {
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    root.addAppender(appender);
    // the loggers that could write what Baba answered, at their most talkative
    Map<Logger, Level> levels = new LinkedHashMap<>();
    for (String name : List.of(
      "org.entur.ror.permission",
      "org.springframework",
      "reactor"
    )) {
      Logger logger = (Logger) LoggerFactory.getLogger(name);
      levels.put(logger, logger.getLevel());
      logger.setLevel(Level.TRACE);
    }
    try {
      BabaClient client = client();
      baba
        .then(
          reply(503, "application/json", "{\"detail\":\"" + SECRET_BODY + "\"}")
        )
        .then(
          reply(400, "application/json", "{\"detail\":\"" + SECRET_BODY + "\"}")
        )
        .then(
          reply(401, "application/json", "{\"detail\":\"" + SECRET_BODY + "\"}")
        )
        .then(
          reply(
            200,
            "application/json",
            "[{\"r\":3,\"o\":\"" + SECRET_BODY + "\"}]"
          )
        )
        .then(reply(200, "application/json", SECRET_BODY + " is not json"))
        .then(reply(200, "application/json", "[\"" + SECRET_BODY + "\"]"));

      for (int i = 0; i < 6; i++) {
        BabaException e = failure(client);
        assertNoSecrets(e);
      }
      for (ILoggingEvent event : snapshot(appender)) {
        String line = text(event);
        assertFalse(line.contains(SECRET_BODY), line);
        assertFalse(line.contains("subject-1"), line);
      }
    } finally {
      root.detachAppender(appender);
      levels.forEach(Logger::setLevel);
    }
  }

  @Test
  void aCallerInterruptedWhileWaitingForTheAnswerKeepsTheFlag()
    throws Exception {
    interruptedWhileWaiting(StubBaba.silent(10_000));
  }

  @Test
  void aCallerInterruptedWhileReadingTheBodyKeepsTheFlag() throws Exception {
    interruptedWhileWaiting(StubBaba.stalledAfterHeaders(10_000));
  }

  /**
   * An interrupt during the body is not repeated by the retry, and leaves no failure in the cache: the next call asks
   * Baba again and gets the answer.
   */
  @Test
  void anInterruptedCallLeavesNoFailureInTheCache() throws Exception {
    baba.then(StubBaba.stalledAfterHeaders(10_000));
    CachingBabaClient cached = retriedAndCached(
      client(baba.baseUrl(), Duration.ofSeconds(20))
    );

    Interrupted result = interruptedAfterTheRequest(() ->
      cached.roleAssignments(USER)
    );

    assertEquals(Kind.UNREACHABLE, result.failure().kind());
    assertTrue(result.flagKept(), "the interrupt flag is lost");
    assertTrue(result.tookMillis() < 5_000, "took " + result.tookMillis());
    assertNoSecrets(result.failure());
    assertEquals(1, baba.seen.size());

    baba.then(reply(200, "application/json", ROLES));
    AtomicReference<List<RoleAssignment>> answer = new AtomicReference<>();
    AtomicReference<Throwable> failed = new AtomicReference<>();
    Thread fresh = new Thread(() -> {
      try {
        answer.set(cached.roleAssignments(USER));
      } catch (Throwable t) {
        failed.set(t);
      }
    });
    fresh.start();
    fresh.join(5_000);

    assertNull(failed.get(), "the second call failed");
    assertNotNull(answer.get(), "the second call did not return");
    assertEquals(1, answer.get().size());
    assertEquals(2, baba.seen.size());
  }

  /** An error whose body stalls after the headers is answered at once, with the kind and the status of the error. */
  @Test
  void aStalledErrorBodyKeepsItsKindAndStatus() {
    assertStalledErrorIs(401, Kind.UNAUTHORIZED);
    assertStalledErrorIs(403, Kind.CLIENT_ERROR);
    assertStalledErrorIs(503, Kind.SERVER_ERROR);
  }

  private void assertStalledErrorIs(int status, Kind kind) {
    baba.then(StubBaba.stalledAfterHeaders(status, 10_000));

    BabaException e = failureWithin(
      1_500,
      client(baba.baseUrl(), Duration.ofSeconds(3))
    );

    assertEquals(kind, e.kind(), "status " + status);
    assertEquals(status, e.status().orElseThrow());
  }

  /** A body over the limit is refused at once: a 2xx is a bad response, and an error keeps its kind. */
  @Test
  void aBodyOverTheLimitIsRefusedAtOnce() {
    assertOverTheLimitIs(200, Kind.BAD_RESPONSE);
    assertOverTheLimitIs(503, Kind.SERVER_ERROR);
  }

  private void assertOverTheLimitIs(int status, Kind kind) {
    baba.then(StubBaba.chunked(status, 8L * 1024 * 1024 + 1));

    BabaException e = failureWithin(
      1_500,
      client(baba.baseUrl(), Duration.ofSeconds(3))
    );

    assertEquals(kind, e.kind(), "status " + status);
  }

  @Test
  void twoRefusalsInARowAreUnauthorizedAfterTwoRequests() {
    baba
      .then(reply(401, "application/json", ""))
      .then(reply(401, "application/json", ""));

    BabaException e = assertThrows(
      BabaException.class,
      () -> new RetryingBabaClient(client(), 1).roleAssignments(USER)
    );

    assertEquals(Kind.UNAUTHORIZED, e.kind());
    assertEquals(
      List.of(authorizationAfter(0), authorizationAfter(1)),
      baba.seen.stream().map(StubBaba.Seen::authorization).toList()
    );
  }

  @Test
  void retryAndCacheTogetherAnswerOnceAndKeepTheAnswer() {
    baba
      .then(reply(503, "application/json", ""))
      .then(reply(200, "application/json", ROLES));
    CachingBabaClient cached = retriedAndCached(client());

    assertEquals(1, cached.roleAssignments(USER).size());
    assertEquals(2, baba.seen.size());

    assertEquals(1, cached.roleAssignments(USER).size());
    assertEquals(2, baba.seen.size());
  }

  @Test
  void retryAndCacheTogetherKeepTheFailure() {
    baba
      .then(reply(503, "application/json", ""))
      .then(reply(503, "application/json", ""));
    CachingBabaClient cached = retriedAndCached(client());

    BabaException first = assertThrows(
      BabaException.class,
      () -> cached.roleAssignments(USER)
    );
    assertEquals(Kind.SERVER_ERROR, first.kind());
    assertEquals(2, baba.seen.size());

    BabaException second = assertThrows(
      BabaException.class,
      () -> cached.roleAssignments(USER)
    );
    assertEquals(Kind.SERVER_ERROR, second.kind());
    assertEquals(2, baba.seen.size());
  }

  @Test
  void aConnectionClosedInTheBodyIsUnreachableAndNotATimeout() {
    baba.then(StubBaba.cutOffInBody());

    BabaException e = assertTimeoutPreemptively(
      Duration.ofSeconds(5),
      () -> failure(client())
    );

    assertEquals(Kind.UNREACHABLE, e.kind());
  }
}
