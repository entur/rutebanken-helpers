package org.entur.ror.permission.restclient;

import static org.entur.ror.permission.restclient.StubBaba.reply;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.entur.ror.permission.AuthenticatedUser;
import org.entur.ror.permission.BabaException;
import org.entur.ror.permission.BabaException.Kind;
import org.entur.ror.permission.RetryingBabaClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RestClientBabaClientTest {

  private static final String ROLES = "[{\"r\":\"viewer\",\"o\":\"RB\"}]";
  private static final String SECRET = "secret-4f1d";
  private static final Duration IMPATIENT = Duration.ofMillis(500);
  private static final AuthenticatedUser USER =
    new AuthenticatedUser.AuthenticatedUserBuilder()
      .withSubject("subject-1")
      .withIssuer("https://example.org/")
      .build();

  /** Hands out tok-1, then tok-2 once tok-1 was refused, and so on. */
  private static class Tokens implements BabaTokenSupplier {

    final List<String> refused = new ArrayList<>();

    @Override
    public synchronized String token() {
      return "tok-" + (refused.size() + 1);
    }

    @Override
    public synchronized void invalidate(String token) {
      refused.add(token);
    }
  }

  private final StubBaba baba;
  private final Tokens tokens = new Tokens();

  RestClientBabaClientTest() throws IOException {
    baba = new StubBaba();
  }

  @AfterEach
  void stop() {
    Thread.interrupted();
    baba.close();
  }

  private RestClientBabaClient client() {
    return new RestClientBabaClient(
      baba.baseUrl(),
      tokens,
      Duration.ofSeconds(5)
    );
  }

  private BabaException failure(RestClientBabaClient client) {
    return assertThrows(
      BabaException.class,
      () -> client.roleAssignments(USER)
    );
  }

  @Test
  void asksWithTheTokenOfThisServiceAndTheClaimsOfTheUser() {
    baba.then(reply(200, ROLES));

    assertEquals("viewer", client().roleAssignments(USER).get(0).r);

    StubBaba.Seen seen = baba.seen.get(0);
    assertEquals("/users/roleAssignments", seen.path());
    assertEquals("Bearer tok-1", seen.authorization());
    assertTrue(seen.body().contains("subject-1"), seen.body());
  }

  @Test
  void aUserIsAskedForAtAuthenticatedUser() {
    baba.then(reply(200, "[{\"username\":\"kari\",\"isClient\":false}]"));

    assertEquals("kari", client().user(USER).username);
    assertEquals("/users/authenticatedUser", baba.seen.get(0).path());
  }

  @Test
  void noAnswerIsNoRoleAssignments() {
    baba.then(reply(204, ""));

    assertEquals(List.of(), client().roleAssignments(USER));
  }

  @Test
  void aStatusIsAKindAndKeepsNothingOfTheBody() {
    int[] statuses = { 400, 403, 500, 503 };
    Kind[] kinds = {
      Kind.CLIENT_ERROR,
      Kind.CLIENT_ERROR,
      Kind.SERVER_ERROR,
      Kind.SERVER_ERROR,
    };
    for (int i = 0; i < statuses.length; i++) {
      baba.then(
        reply(statuses[i], "{\"detail\":\"" + SECRET + " subject-1\"}")
      );

      BabaException e = failure(client());

      assertEquals(kinds[i], e.kind());
      assertEquals(statuses[i], e.status().orElseThrow());
      assertFalse(e.getMessage().contains(SECRET), e.getMessage());
      assertFalse(e.getMessage().contains("tok-"), e.getMessage());
    }
  }

  @Test
  void aRefusedTokenIsDroppedAndTheRepeatUsesTheNextOne() {
    baba.then(reply(401, "")).then(reply(200, ROLES));
    RetryingBabaClient retrying = new RetryingBabaClient(client(), 2);

    assertEquals("viewer", retrying.roleAssignments(USER).get(0).r);

    assertEquals(List.of("tok-1"), tokens.refused);
    assertEquals("Bearer tok-1", baba.seen.get(0).authorization());
    assertEquals("Bearer tok-2", baba.seen.get(1).authorization());
  }

  @Test
  void aBodyThatIsNotWhatWasAskedForIsABadResponse() {
    baba.then(reply(200, "[{\"r\":\"viewer\",\"unknown\":1}]"));

    assertEquals(Kind.BAD_RESPONSE, failure(client()).kind());
  }

  @Test
  void aBodyOverTheLimitIsABadResponse() {
    baba.then(reply(200, "[" + " ".repeat(9 * 1024 * 1024) + "]"));

    assertEquals(Kind.BAD_RESPONSE, failure(client()).kind());
  }

  @Test
  void aStalledAnswerIsATimeoutWithinTheBound() {
    baba.then(StubBaba.silent(10_000));
    long start = System.nanoTime();

    BabaException e = failure(
      new RestClientBabaClient(baba.baseUrl(), tokens, IMPATIENT)
    );

    assertEquals(Kind.TIMEOUT, e.kind());
    assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 2_000);
  }

  @Test
  void aStalledBodyIsATimeoutWithinTheBound() {
    baba.then(StubBaba.stalledBody(10_000, new CountDownLatch(1)));
    long start = System.nanoTime();

    BabaException e = failure(
      new RestClientBabaClient(baba.baseUrl(), tokens, IMPATIENT)
    );

    assertEquals(Kind.TIMEOUT, e.kind());
    assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 2_000);
  }

  @Test
  void aBabaThatIsNotThereIsUnreachable() {
    String url = baba.baseUrl();
    baba.close();

    BabaException e = failure(
      new RestClientBabaClient(url, tokens, Duration.ofSeconds(5))
    );

    assertEquals(Kind.UNREACHABLE, e.kind());
  }

  @Test
  void aCallerInterruptedWhileWaitingKeepsTheFlag() throws Exception {
    interruptedCall(StubBaba.silent(10_000), baba::awaitRequest);
  }

  /** On JDK 17 the body stream swallows an interrupt of the thread that reads it. */
  @Test
  void aCallerInterruptedWhileReadingTheBodyKeepsTheFlag() throws Exception {
    CountDownLatch bodyStarted = new CountDownLatch(1);
    interruptedCall(
      StubBaba.stalledBody(10_000, bodyStarted),
      () ->
        assertTrue(
          bodyStarted.await(5, TimeUnit.SECONDS),
          "the body never started"
        )
    );
  }

  private interface Wait {
    void run() throws Exception;
  }

  /** Interrupts a caller once {@code ready} says Baba is in the state under test. */
  private void interruptedCall(StubBaba.Reply reply, Wait ready)
    throws Exception {
    baba.then(reply);
    RestClientBabaClient client = client();
    boolean[] flagKept = new boolean[1];
    Kind[] kind = new Kind[1];
    Thread caller = new Thread(() -> {
      try {
        client.roleAssignments(USER);
      } catch (BabaException e) {
        kind[0] = e.kind();
        flagKept[0] = Thread.currentThread().isInterrupted();
      }
    });
    caller.start();
    ready.run();
    caller.interrupt();
    caller.join(3_000);

    assertFalse(caller.isAlive(), "the caller was not released");
    assertEquals(Kind.UNREACHABLE, kind[0]);
    assertTrue(flagKept[0]);
  }

  @Test
  void noTokenIsUnauthorizedAndNothingIsSent() {
    BabaTokenSupplier none = new BabaTokenSupplier() {
      public String token() {
        return null;
      }

      public void invalidate(String refused) {}
    };

    BabaException e = failure(
      new RestClientBabaClient(baba.baseUrl(), none, Duration.ofSeconds(5))
    );

    assertEquals(Kind.UNAUTHORIZED, e.kind());
    assertTrue(baba.seen.isEmpty());
  }

  @Test
  void aSupplierThatFailsIsUnauthorizedAndItsMessageIsNotCopied() {
    BabaTokenSupplier broken = new BabaTokenSupplier() {
      public String token() {
        throw new IllegalStateException(SECRET);
      }

      public void invalidate(String refused) {}
    };

    BabaException e = failure(
      new RestClientBabaClient(baba.baseUrl(), broken, Duration.ofSeconds(5))
    );

    assertEquals(Kind.UNAUTHORIZED, e.kind());
    assertFalse(e.getMessage().contains(SECRET), e.getMessage());
  }

  @Test
  void aTokenThatArrivesAfterTheCallerGaveUpSendsNothing() throws Exception {
    BabaTokenSupplier slow = new BabaTokenSupplier() {
      public String token() {
        try {
          Thread.sleep(1_000);
        } catch (InterruptedException e) {
          // the worker was released; a supplier that swallows this is the case under test
        }
        return "late";
      }

      public void invalidate(String refused) {}
    };

    BabaException e = failure(
      new RestClientBabaClient(baba.baseUrl(), slow, Duration.ofMillis(200))
    );
    Thread.sleep(1_500);

    assertEquals(Kind.TIMEOUT, e.kind());
    assertTrue(baba.seen.isEmpty());
  }

  @Test
  void aCauseChainThatLeadsBackToItselfEnds() {
    RuntimeException loop = new RuntimeException() {
      @Override
      public synchronized Throwable getCause() {
        return this;
      }
    };

    assertFalse(RestClientBabaClient.hasCause(loop, IOException.class));
    assertTrue(RestClientBabaClient.hasCause(loop, RuntimeException.class));
  }
}
