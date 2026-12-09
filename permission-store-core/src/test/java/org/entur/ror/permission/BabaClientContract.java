package org.entur.ror.permission;

import static org.entur.ror.permission.StubBaba.reply;
import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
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
    interruptedWhileWaiting(reply, client -> client);
  }

  private void interruptedWhileWaiting(
    StubBaba.Reply reply,
    Function<BabaClient, BabaClient> wrap
  ) throws Exception {
    baba.then(reply);
    BabaClient client = wrap.apply(
      client(baba.baseUrl(), Duration.ofSeconds(20))
    );

    Interrupted result = interruptedAfterTheRequest(() ->
      client.roleAssignments(USER)
    );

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

  @Test
  void anAnswerWithOneObjectOnEachLineIsABadResponse() {
    baba.then(
      reply(200, "application/x-ndjson", "{\"r\":\"a\"}\n{\"r\":\"b\"}\n")
    );

    assertEquals(Kind.BAD_RESPONSE, failure(client()).kind());
  }

  @Test
  void aRefusalIsUnauthorizedAndNotTriedAgainHere() {
    baba.then(reply(401, "application/json", ""));

    BabaException e = failure(client());

    assertEquals(Kind.UNAUTHORIZED, e.kind());
    assertEquals(401, e.status().orElseThrow());
    assertEquals(1, baba.seen.size());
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
  void aServerErrorIsAServerError() {
    baba.then(reply(503, "application/json", ""));

    BabaException e = failure(client());

    assertEquals(Kind.SERVER_ERROR, e.kind());
    assertEquals(503, e.status().orElseThrow());
    assertEquals(1, baba.seen.size());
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

  @Test
  void aBodyThatStallsAfterTheHeadersIsBounded() {
    baba.then(StubBaba.stalledAfterHeaders(10_000));

    long start = System.nanoTime();
    BabaException e = assertTimeoutPreemptively(
      Duration.ofSeconds(5),
      () -> failure(client())
    );
    long took = Duration.ofNanos(System.nanoTime() - start).toMillis();

    assertEquals(Kind.TIMEOUT, e.kind());
    assertTrue(took < 3_000, "took " + took + " ms");
  }

  @Test
  void noAnswerAtAllIsBounded() {
    baba.then(StubBaba.silent(10_000));

    BabaException e = assertTimeoutPreemptively(
      Duration.ofSeconds(5),
      () -> failure(client())
    );

    assertEquals(Kind.TIMEOUT, e.kind());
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
  void aUserIsNotNothingEvenWhenTheAnswerIs204() {
    baba.then(reply(204, "application/json", ""));
    BabaClient client = client();

    BabaException e = assertThrows(
      BabaException.class,
      () -> client.user(USER)
    );

    assertEquals(Kind.BAD_RESPONSE, e.kind());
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

  @Test
  void noUserIsABadResponse() {
    baba.then(reply(200, "application/json", "[]"));
    assertEquals(
      Kind.BAD_RESPONSE,
      assertThrows(BabaException.class, () -> client().user(USER)).kind()
    );
  }

  @Test
  void neitherTheClaimsNorTheBodyOfAnAnswerAreInAFailureOrALogLine() {
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    root.addAppender(appender);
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

  @Test
  void anInterruptDuringTheBodyIsNotRepeatedAndNotKept() throws Exception {
    AtomicReference<BabaClient> composed = new AtomicReference<>();
    interruptedWhileWaiting(
      StubBaba.stalledAfterHeaders(10_000),
      client -> {
        composed.set(
          new CachingBabaClient(
            new RetryingBabaClient(client, 2),
            Duration.ofSeconds(10),
            Duration.ofSeconds(30),
            10
          )
        );
        return composed.get();
      }
    );

    assertEquals(1, baba.seen.size());
    baba.then(reply(200, "application/json", ROLES));
    assertEquals(1, composed.get().roleAssignments(USER).size());
    assertEquals(2, baba.seen.size());
  }

  @Test
  void anInterruptedCallerIsUnreachableAndKeepsTheFlag() throws Exception {
    baba.then(StubBaba.silent(10_000));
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
  }

  @Test
  void anInterruptedCallLeavesNoFailureInTheCache() throws Exception {
    baba.then(StubBaba.stalledAfterHeaders(10_000));
    CachingBabaClient cached = new CachingBabaClient(
      new RetryingBabaClient(client(baba.baseUrl(), Duration.ofSeconds(20)), 2),
      Duration.ofSeconds(30),
      Duration.ofSeconds(30),
      10
    );

    Interrupted result = interruptedAfterTheRequest(() ->
      cached.roleAssignments(USER)
    );

    assertEquals(Kind.UNREACHABLE, result.failure().kind());
    assertTrue(result.flagKept(), "the interrupt flag is lost");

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

  @Test
  void theContentTypeOfAnAnswerIsNotRead() {
    baba.then(reply(200, "garbage", ROLES));

    assertEquals(1, client().roleAssignments(USER).size());
  }

  @Test
  void aRefusalIsUnauthorizedEvenWhenTheBodyStalls() {
    baba.then(StubBaba.stalledAfterHeaders(401, 10_000));

    BabaException e = failureWithin(
      1_500,
      client(baba.baseUrl(), Duration.ofSeconds(3))
    );

    assertEquals(Kind.UNAUTHORIZED, e.kind());
  }

  @Test
  void aClientErrorWithABodyThatStallsIsAClientError() {
    baba.then(StubBaba.stalledAfterHeaders(403, 10_000));

    BabaException e = failureWithin(
      1_500,
      client(baba.baseUrl(), Duration.ofSeconds(3))
    );

    assertEquals(Kind.CLIENT_ERROR, e.kind());
    assertEquals(403, e.status().orElseThrow());
  }

  @Test
  void aServerErrorWithABodyThatStallsIsAServerError() {
    baba.then(StubBaba.stalledAfterHeaders(503, 10_000));

    BabaException e = failureWithin(
      1_500,
      client(baba.baseUrl(), Duration.ofSeconds(3))
    );

    assertEquals(Kind.SERVER_ERROR, e.kind());
    assertEquals(503, e.status().orElseThrow());
  }

  @Test
  void aBodyOverTheLimitIsABadResponseAtOnce() {
    baba.then(StubBaba.chunked(200, 8L * 1024 * 1024 + 1));

    BabaException e = failureWithin(
      1_500,
      client(baba.baseUrl(), Duration.ofSeconds(3))
    );

    assertEquals(Kind.BAD_RESPONSE, e.kind());
  }

  @Test
  void aServerErrorWithABodyOverTheLimitIsStillAServerError() {
    baba.then(StubBaba.chunked(503, 8L * 1024 * 1024 + 1));

    BabaException e = failureWithin(
      1_500,
      client(baba.baseUrl(), Duration.ofSeconds(3))
    );

    assertEquals(Kind.SERVER_ERROR, e.kind());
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
    CachingBabaClient cached = new CachingBabaClient(
      new RetryingBabaClient(client(), 2),
      Duration.ofSeconds(30),
      Duration.ofSeconds(30),
      10
    );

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
    CachingBabaClient cached = new CachingBabaClient(
      new RetryingBabaClient(client(), 2),
      Duration.ofSeconds(30),
      Duration.ofSeconds(30),
      10
    );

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
  void aRedirectIsABadResponseAndIsNotFollowed() {
    baba.then(exchange -> {
      exchange.getResponseHeaders().add("Location", "/elsewhere");
      exchange.sendResponseHeaders(302, -1);
    });

    BabaException e = failure(client());

    assertEquals(Kind.BAD_RESPONSE, e.kind());
    assertEquals(302, e.status().orElseThrow());
    assertEquals(1, baba.seen.size());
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
