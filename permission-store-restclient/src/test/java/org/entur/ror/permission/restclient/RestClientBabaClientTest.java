package org.entur.ror.permission.restclient;

import static org.entur.ror.permission.restclient.StubBaba.reply;
import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.entur.ror.permission.AuthenticatedUser;
import org.entur.ror.permission.BabaClient;
import org.entur.ror.permission.BabaException;
import org.entur.ror.permission.BabaException.Kind;
import org.entur.ror.permission.CachingBabaClient;
import org.entur.ror.permission.RetryingBabaClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClientException;

class RestClientBabaClientTest {

  private static final String ROLES = "[{\"r\":\"viewer\",\"o\":\"RB\"}]";
  private static final AuthenticatedUser USER =
    new AuthenticatedUser.AuthenticatedUserBuilder()
      .withSubject("subject-1")
      .withIssuer("https://example.org/")
      .build();

  /** Hands out t1, then t2 after t1 is invalidated. */
  private static class Tokens implements BabaTokenSupplier {

    final List<String> invalidated = new ArrayList<>();
    private int n = 1;

    @Override
    public synchronized String token() {
      return "t" + n;
    }

    @Override
    public synchronized void invalidate(String refused) {
      invalidated.add(refused);
      n++;
    }
  }

  private StubBaba baba;
  private Tokens tokens;

  @BeforeEach
  void start() throws Exception {
    baba = new StubBaba();
    tokens = new Tokens();
  }

  @AfterEach
  void stop() {
    Thread.interrupted();
    baba.close();
  }

  private RestClientBabaClient client() {
    return new RestClientBabaClient(
      baba.baseUrl() + "/",
      tokens,
      Duration.ofMillis(500)
    );
  }

  private BabaException failure(BabaClient client) {
    return assertThrows(
      BabaException.class,
      () -> client.roleAssignments(USER)
    );
  }

  @Test
  void asksWithTheTokenOfThisServiceAndTheClaimsOfTheUser() {
    baba.then(reply(200, "application/json", ROLES));

    List<RoleAssignment> roles = client().roleAssignments(USER);

    assertEquals("viewer", roles.get(0).r);
    StubBaba.Seen seen = baba.seen.get(0);
    assertEquals("/roleAssignments", seen.path());
    assertEquals("Bearer t1", seen.authorization());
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
    assertEquals(
      "application/json",
      baba.seen.get(0).accept(),
      "only JSON is asked for"
    );
  }

  @Test
  void aRefusedTokenIsDroppedAndNotTriedAgainHere() {
    baba.then(reply(401, "application/json", ""));

    BabaException e = failure(client());

    assertEquals(Kind.UNAUTHORIZED, e.kind());
    assertEquals(401, e.status().orElseThrow());
    assertEquals(List.of("t1"), tokens.invalidated);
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
      List.of("Bearer t1", "Bearer t2"),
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
    baba.then(
      reply(400, "application/json", "{\"detail\":\"echo subject-1 t1\"}")
    );

    BabaException e = failure(client());

    assertEquals(Kind.CLIENT_ERROR, e.kind());
    assertEquals(400, e.status().orElseThrow());
    assertFalse(e.getMessage().contains("subject-1"));
    assertFalse(e.getMessage().contains("t1"));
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
    assertFalse(e.getCause() instanceof RestClientException);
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
    try (ServerSocket socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    RestClientBabaClient client = new RestClientBabaClient(
      "http://127.0.0.1:" + port,
      tokens,
      Duration.ofMillis(500)
    );

    assertEquals(Kind.UNREACHABLE, failure(client).kind());
  }

  @Test
  void noBodyIsNotAnAnswerButA204IsNothing() {
    baba
      .then(reply(200, "application/json", ""))
      .then(reply(204, "application/json", ""));
    RestClientBabaClient client = client();

    assertEquals(Kind.BAD_RESPONSE, failure(client).kind());
    assertEquals(List.of(), client.roleAssignments(USER));
  }

  @Test
  void aUserIsNotNothingEvenWhenTheAnswerIs204() {
    baba.then(reply(204, "application/json", ""));
    RestClientBabaClient client = client();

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

  private static final String SECRET_TOKEN = "tok-9f3a1c-secret";
  private static final String SECRET_BODY = "body-marker-77c2e1";

  private static void assertNoSecrets(Throwable failure) {
    List<String> texts = new ArrayList<>();
    for (Throwable t = failure; t != null; t = t.getCause()) {
      texts.add(String.valueOf(t));
      texts.add(String.valueOf(t.getMessage()));
    }
    for (String text : texts) {
      assertFalse(text.contains(SECRET_TOKEN), text);
      assertFalse(text.contains(SECRET_BODY), text);
      assertFalse(text.contains("subject-1"), text);
    }
  }

  private static String text(ILoggingEvent event) {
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

  @Test
  void noTokenAndNoBodyIsInAFailureOrALogLine() {
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    root.addAppender(appender);
    try {
      RestClientBabaClient client = new RestClientBabaClient(
        baba.baseUrl(),
        new BabaTokenSupplier() {
          @Override
          public String token() {
            return SECRET_TOKEN;
          }

          @Override
          public void invalidate(String refused) {
            // a token that is not kept
          }
        },
        Duration.ofMillis(500)
      );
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
            "[{\"r\":3,\"x\":\"" + SECRET_BODY + "\"}]"
          )
        )
        .then(reply(200, "application/json", SECRET_BODY + " is not json"))
        .then(reply(200, "application/json", "[\"" + SECRET_BODY + "\"]"));

      for (int i = 0; i < 6; i++) {
        BabaException e = failure(client);
        assertNoSecrets(e);
      }
      assertFalse(appender.list.isEmpty());
      for (ILoggingEvent event : appender.list) {
        String line = text(event);
        assertFalse(line.contains(SECRET_TOKEN), line);
        assertFalse(line.contains(SECRET_BODY), line);
        assertFalse(line.contains("subject-1"), line);
      }
    } finally {
      root.detachAppender(appender);
    }
  }

  private void interruptedWhileWaiting(StubBaba.Reply reply) throws Exception {
    interruptedWhileWaiting(reply, client -> client);
  }

  private void interruptedWhileWaiting(
    StubBaba.Reply reply,
    Function<RestClientBabaClient, BabaClient> wrap
  ) throws Exception {
    baba.then(reply);
    BabaClient client = wrap.apply(
      new RestClientBabaClient(baba.baseUrl(), tokens, Duration.ofSeconds(20))
    );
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
      e = failure(client);
      flag = Thread.currentThread().isInterrupted();
    } finally {
      interrupter.interrupt();
      Thread.interrupted();
      interrupter.join(1000);
    }
    long took = Duration.ofNanos(System.nanoTime() - start).toMillis();

    assertTrue(flag, "the interrupt flag is lost, kind " + e.kind());

    assertTrue(took < 5_000, "took " + took + " ms");
    assertNoSecrets(e);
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
  void theContentTypeOfAnAnswerIsNotRead() {
    baba.then(reply(200, "garbage", ROLES));

    assertEquals(1, client().roleAssignments(USER).size());
  }

  @Test
  void aTokenThatTakesTooLongIsATimeoutAndNothingIsSent() {
    BabaTokenSupplier hanging = new BabaTokenSupplier() {
      @Override
      public String token() {
        try {
          Thread.sleep(10_000);
        } catch (InterruptedException e) {
          // a supplier that swallows the interrupt and still returns a token
        }
        return "late";
      }

      @Override
      public void invalidate(String refused) {
        // a token that is not kept
      }
    };
    RestClientBabaClient client = new RestClientBabaClient(
      baba.baseUrl(),
      hanging,
      Duration.ofMillis(500)
    );

    BabaException e = failureWithin(1_500, client);

    assertEquals(Kind.TIMEOUT, e.kind());
    assertNothingIsSentLater();
  }

  /** A worker that was given up may still get its token later: it must not send. */
  private void assertNothingIsSentLater() {
    try {
      Thread.sleep(700);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    assertTrue(baba.seen.isEmpty());
  }

  @Test
  void aConnectThatIsTooSlowIsUnreachableAndSoTriedAgain() {
    BabaException e = RestClientBabaClient.unreachable(
      new org.springframework.web.client.ResourceAccessException(
        "I/O error",
        new java.net.http.HttpConnectTimeoutException("connect timed out")
      )
    );

    assertEquals(Kind.UNREACHABLE, e.kind());
  }

  @Test
  void aCallerInterruptedWhileTheTokenIsFetchedKeepsTheFlag() {
    Thread caller = Thread.currentThread();
    BabaTokenSupplier hanging = new BabaTokenSupplier() {
      @Override
      public String token() {
        caller.interrupt();
        try {
          Thread.sleep(10_000);
        } catch (InterruptedException e) {
          // a supplier that swallows the interrupt and still returns a token
        }
        return "late";
      }

      @Override
      public void invalidate(String refused) {
        // a token that is not kept
      }
    };
    RestClientBabaClient client = new RestClientBabaClient(
      baba.baseUrl(),
      hanging,
      Duration.ofSeconds(20)
    );

    long start = System.nanoTime();
    BabaException e = failure(client);
    boolean flag = Thread.currentThread().isInterrupted();
    Thread.interrupted();

    assertTrue(flag, "the interrupt flag is lost, kind " + e.kind());
    assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 5_000);
    assertNothingIsSentLater();
  }

  @Test
  void aBaseUrlThatIsNotAUrlFailsWhenTheClientIsMade() {
    for (String url : List.of(
      "baba.example.org/services/organisations/users",
      "http://bad host/users",
      "/users",
      ""
    )) {
      assertThrows(
        IllegalArgumentException.class,
        () -> new RestClientBabaClient(url, tokens),
        url
      );
    }
    assertThrows(
      NullPointerException.class,
      () -> new RestClientBabaClient(baba.baseUrl(), null)
    );
  }

  private RestClientBabaClient clientWithLongWait() {
    return new RestClientBabaClient(
      baba.baseUrl(),
      tokens,
      Duration.ofSeconds(3)
    );
  }

  private BabaException failureWithin(
    long millis,
    RestClientBabaClient client
  ) {
    long start = System.nanoTime();
    BabaException e = failure(client);
    long took = Duration.ofNanos(System.nanoTime() - start).toMillis();
    assertTrue(took < millis, "took " + took + " ms, kind " + e.kind());
    return e;
  }

  @Test
  void aRefusedTokenIsDroppedEvenWhenTheBodyStalls() {
    baba.then(StubBaba.stalledAfterHeaders(401, 10_000));

    BabaException e = failureWithin(1_500, clientWithLongWait());

    assertEquals(Kind.UNAUTHORIZED, e.kind());
    assertEquals(List.of("t1"), tokens.invalidated);
  }

  @Test
  void aClientErrorWithABodyThatStallsIsAClientError() {
    baba.then(StubBaba.stalledAfterHeaders(403, 10_000));

    BabaException e = failureWithin(1_500, clientWithLongWait());

    assertEquals(Kind.CLIENT_ERROR, e.kind());
    assertEquals(403, e.status().orElseThrow());
  }

  @Test
  void aServerErrorWithABodyThatStallsIsAServerError() {
    baba.then(StubBaba.stalledAfterHeaders(503, 10_000));

    BabaException e = failureWithin(1_500, clientWithLongWait());

    assertEquals(Kind.SERVER_ERROR, e.kind());
    assertEquals(503, e.status().orElseThrow());
  }

  @Test
  void aBodyOverTheLimitIsABadResponseAtOnce() {
    baba.then(StubBaba.chunked(200, 8L * 1024 * 1024 + 1));

    BabaException e = failureWithin(1_500, clientWithLongWait());

    assertEquals(Kind.BAD_RESPONSE, e.kind());
  }

  @Test
  void aServerErrorWithABodyOverTheLimitIsStillAServerError() {
    baba.then(StubBaba.chunked(503, 8L * 1024 * 1024 + 1));

    BabaException e = failureWithin(1_500, clientWithLongWait());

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
    assertEquals(2, baba.seen.size());
    assertEquals(List.of("t1", "t2"), tokens.invalidated);
  }

  @Test
  void aTokenThatCannotBeDroppedDoesNotLeakThroughTheFailure() {
    baba.then(reply(401, "application/json", ""));
    BabaTokenSupplier supplier = new BabaTokenSupplier() {
      @Override
      public String token() {
        return SECRET_TOKEN;
      }

      @Override
      public void invalidate(String refused) {
        throw new IllegalStateException("cannot drop " + refused);
      }
    };

    BabaException e = failure(
      new RestClientBabaClient(baba.baseUrl(), supplier, Duration.ofMillis(500))
    );

    assertEquals(Kind.UNAUTHORIZED, e.kind());
    assertEquals(401, e.status().orElseThrow());
    assertNull(e.getCause());
    assertTrue(
      e.getMessage().contains("IllegalStateException"),
      e.getMessage()
    );
    assertNoSecrets(e);
  }

  @Test
  void noTokenIsUnauthorizedAndNothingIsSent() {
    RestClientBabaClient client = new RestClientBabaClient(
      baba.baseUrl(),
      new BabaTokenSupplier() {
        @Override
        public String token() {
          return null;
        }

        @Override
        public void invalidate(String refused) {
          // a token that is not kept
        }
      },
      Duration.ofMillis(500)
    );

    BabaException e = failure(client);

    assertEquals(Kind.UNAUTHORIZED, e.kind());
    assertTrue(baba.seen.isEmpty());
  }

  @Test
  void aTokenSupplierThatFailsIsUnauthorizedWithoutItsMessageOrCause() {
    RestClientBabaClient client = new RestClientBabaClient(
      baba.baseUrl(),
      new BabaTokenSupplier() {
        @Override
        public String token() {
          throw new IllegalStateException("secret-in-message");
        }

        @Override
        public void invalidate(String refused) {
          // a token that is not kept
        }
      },
      Duration.ofMillis(500)
    );

    BabaException e = failure(client);

    assertEquals(Kind.UNAUTHORIZED, e.kind());
    assertNull(e.getCause());
    assertTrue(e.getMessage().contains("IllegalStateException"));
    assertFalse(e.getMessage().contains("secret-in-message"));
    assertTrue(baba.seen.isEmpty());
  }

  @Test
  void aBabaExceptionFromTheTokenSupplierIsPassedOn() {
    BabaException thrown = new BabaException(Kind.UNREACHABLE, "no token yet");
    RestClientBabaClient client = new RestClientBabaClient(
      baba.baseUrl(),
      new BabaTokenSupplier() {
        @Override
        public String token() {
          throw thrown;
        }

        @Override
        public void invalidate(String refused) {
          // a token that is not kept
        }
      },
      Duration.ofMillis(500)
    );

    assertSame(thrown, failure(client));
    assertTrue(baba.seen.isEmpty());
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

  @Test
  void aTimeoutOfNoTimeIsRefused() {
    assertThrows(
      IllegalArgumentException.class,
      () -> new RestClientBabaClient(baba.baseUrl(), tokens, Duration.ZERO)
    );
    assertThrows(
      IllegalArgumentException.class,
      () ->
        new RestClientBabaClient(baba.baseUrl(), tokens, Duration.ofSeconds(-1))
    );
  }
}
