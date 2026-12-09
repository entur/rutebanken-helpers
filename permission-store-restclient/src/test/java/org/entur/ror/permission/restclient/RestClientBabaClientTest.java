package org.entur.ror.permission.restclient;

import static org.entur.ror.permission.StubBaba.reply;
import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.entur.ror.permission.BabaClient;
import org.entur.ror.permission.BabaClientContract;
import org.entur.ror.permission.BabaException;
import org.entur.ror.permission.BabaException.Kind;
import org.entur.ror.permission.RetryingBabaClient;
import org.entur.ror.permission.StubBaba;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClientException;

/**
 * The behaviour of {@link RestClientBabaClient} that the contract does not hold: its token supplier, its worker thread,
 * its connect timeout, its base URL and its strict reading of unknown fields.
 */
class RestClientBabaClientTest extends BabaClientContract {

  private static final String SECRET_TOKEN = "tok-9f3a1c-secret";
  private static final String SECRET_BODY = "body-marker-77c2e1";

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

  private final Tokens tokens = new Tokens();

  @Override
  protected BabaClient client(String baseUrl, Duration timeout) {
    return new RestClientBabaClient(baseUrl, tokens, timeout);
  }

  @Override
  protected String authorizationAfter(int refusals) {
    return "Bearer t" + (refusals + 1);
  }

  private static void assertNoSecretsOf(Throwable failure) {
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

  @Test
  void onlyJsonIsAskedFor() {
    baba.then(reply(200, "application/json", ROLES));

    client().roleAssignments(USER);

    assertEquals("application/json", baba.seen.get(0).accept());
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
  void aRefusedTokenIsDroppedEvenWhenTheBodyStalls() {
    baba.then(StubBaba.stalledAfterHeaders(401, 10_000));

    BabaException e = failureWithin(
      1_500,
      new RestClientBabaClient(baba.baseUrl(), tokens, Duration.ofSeconds(3))
    );

    assertEquals(Kind.UNAUTHORIZED, e.kind());
    assertEquals(List.of("t1"), tokens.invalidated);
  }

  @Test
  void twoRefusalsDropOneTokenEach() {
    baba
      .then(reply(401, "application/json", ""))
      .then(reply(401, "application/json", ""));

    assertThrows(
      BabaException.class,
      () -> new RetryingBabaClient(client(), 1).roleAssignments(USER)
    );

    assertEquals(List.of("t1", "t2"), tokens.invalidated);
  }

  @Test
  void aStalledBodyIsATimeoutThatIsNotASpringException() {
    baba.then(StubBaba.stalledAfterHeaders(10_000));

    BabaException e = assertTimeoutPreemptively(
      Duration.ofSeconds(5),
      () -> failure(client())
    );

    assertEquals(Kind.TIMEOUT, e.kind());
    assertFalse(e.getCause() instanceof RestClientException);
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
    assertNoSecretsOf(e);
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
        assertNoSecretsOf(e);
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
