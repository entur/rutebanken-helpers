package org.entur.ror.permission;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;
import org.entur.ror.permission.BabaException.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.WebClientRequestException;

class WebClientFailuresTest {

  /** Named like the read timeout of a connector, which this module does not depend on. */
  private static class ReadTimeoutException extends IOException {}

  @AfterEach
  void clearInterrupt() {
    Thread.interrupted();
  }

  private static WebClientRequestException request(Throwable cause) {
    return new WebClientRequestException(
      cause,
      HttpMethod.POST,
      URI.create("http://baba.example.org/roleAssignments"),
      HttpHeaders.EMPTY
    );
  }

  private static Kind kind(RuntimeException failure) {
    return WebClientFailures.of(failure).kind();
  }

  @Test
  void aBabaExceptionPassesUnchanged() {
    BabaException refused = BabaException.forStatus(401);

    assertSame(
      refused,
      WebClientFailures.of(new IllegalStateException(refused))
    );
  }

  @Test
  void anInterruptIsUnreachableAndLeavesTheFlagSet() {
    BabaException e = WebClientFailures.of(
      new IllegalStateException(new InterruptedException())
    );

    assertEquals(Kind.UNREACHABLE, e.kind());
    assertTrue(Thread.currentThread().isInterrupted());
  }

  @Test
  void anAnswerOverTheLimitIsABadResponse() {
    assertEquals(
      Kind.BAD_RESPONSE,
      kind(new DataBufferLimitException("too much"))
    );
  }

  @Test
  void aConnectThatFailsIsUnreachable() {
    assertEquals(Kind.UNREACHABLE, kind(request(new ConnectException())));
    assertEquals(
      Kind.UNREACHABLE,
      kind(request(new HttpConnectTimeoutException("slow connect")))
    );
  }

  @Test
  void aTimeoutAfterTheConnectIsATimeout() {
    assertEquals(Kind.TIMEOUT, kind(request(new SocketTimeoutException())));
    assertEquals(Kind.TIMEOUT, kind(request(new HttpTimeoutException("slow"))));
    assertEquals(Kind.TIMEOUT, kind(request(new ReadTimeoutException())));
    assertEquals(Kind.TIMEOUT, kind(request(new TimeoutException())));
  }

  @Test
  void aTimeoutOfThePipelineIsATimeout() {
    assertEquals(
      Kind.TIMEOUT,
      kind(new IllegalStateException(new TimeoutException()))
    );
  }

  @Test
  void anythingElseIsUnreachableAndKeepsOnlyAnIoCause() {
    IOException io = new IOException("reset");

    BabaException withIo = WebClientFailures.of(
      new IllegalStateException("secret text", io)
    );
    BabaException withBug = WebClientFailures.of(
      new IllegalStateException("secret text", new NullPointerException())
    );

    assertEquals(Kind.UNREACHABLE, withIo.kind());
    assertSame(io, withIo.getCause());
    assertEquals(Kind.UNREACHABLE, withBug.kind());
    assertNull(withBug.getCause());
    assertFalse(withIo.getMessage().contains("secret text"));
  }
}
