package org.entur.ror.permission;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;
import org.entur.ror.permission.BabaException.Kind;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

/** Tells what a failed WebClient call means for Baba: which {@link Kind}, and which cause is safe to keep. */
final class WebClientFailures {

  private WebClientFailures() {}

  /**
   * Maps what the call threw. A {@link BabaException} passes unchanged. An interrupt of the caller is
   * {@link Kind#UNREACHABLE} and leaves the flag set. Anything else is classified by its cause chain, and a message of
   * the original is never copied.
   */
  static BabaException of(RuntimeException e) {
    BabaException babaFailure = Causes.find(e, BabaException.class);
    if (babaFailure != null) {
      return babaFailure;
    }
    InterruptedException interrupt = Causes.find(e, InterruptedException.class);
    if (interrupt != null) {
      if (!Thread.currentThread().isInterrupted()) {
        Thread.currentThread().interrupt();
      }
      return new BabaException(
        Kind.UNREACHABLE,
        "interrupted while waiting for Baba",
        interrupt
      );
    }
    if (Causes.find(e, DataBufferLimitException.class) != null) {
      return new BabaException(Kind.BAD_RESPONSE, "Baba's answer is too long");
    }
    WebClientRequestException request = Causes.find(
      e,
      WebClientRequestException.class
    );
    if (request != null) {
      return requestFailure(request);
    }
    if (Causes.find(e, TimeoutException.class) != null) {
      return new BabaException(Kind.TIMEOUT, "Baba did not answer in time");
    }
    return new BabaException(
      Kind.UNREACHABLE,
      "Baba could not be reached: " + e.getClass().getSimpleName(),
      safeCause(e)
    );
  }

  /**
   * A failure while the connection is made, a refused connect or a connect that is too slow, is
   * {@link Kind#UNREACHABLE}, so that it is tried again. Any other timeout in the cause chain is {@link Kind#TIMEOUT}:
   * a read that waits too long has used the whole wait of the call. The connector's timeouts are matched by name, so
   * that the classes of a connector are not needed here: a connector's connect timeout is a {@link ConnectException}
   * (checked first), and its read timeout is named {@code ...TimeoutException}. The rest is {@link Kind#UNREACHABLE}.
   */
  private static BabaException requestFailure(
    WebClientRequestException request
  ) {
    if (
      Causes.find(request, ConnectException.class) != null ||
      Causes.find(request, HttpConnectTimeoutException.class) != null
    ) {
      return new BabaException(
        Kind.UNREACHABLE,
        "Baba could not be reached in time",
        request
      );
    }
    if (
      Causes.find(request, TimeoutException.class) != null ||
      Causes.find(request, SocketTimeoutException.class) != null ||
      Causes.find(request, HttpTimeoutException.class) != null ||
      namedTimeout(request)
    ) {
      return new BabaException(
        Kind.TIMEOUT,
        "Baba did not answer in time",
        request
      );
    }
    return new BabaException(
      Kind.UNREACHABLE,
      "Baba could not be reached: " + request.getClass().getSimpleName(),
      request
    );
  }

  /** A cause whose class name ends in {@code TimeoutException}, such as the read timeout of a connector. */
  private static boolean namedTimeout(Throwable e) {
    return Causes
      .chain(e)
      .stream()
      .anyMatch(t -> t.getClass().getSimpleName().endsWith("TimeoutException"));
  }

  /**
   * The cause of an unexpected failure, kept only when it is an I/O failure with no decoding or limit in its chain:
   * a decoder's exception can carry the body of the answer.
   */
  private static Throwable safeCause(Throwable e) {
    Throwable cause = e.getCause();
    if (!(cause instanceof IOException)) {
      return null;
    }
    if (
      Causes.find(cause, DataBufferLimitException.class) != null ||
      Causes.find(cause, WebClientResponseException.class) != null
    ) {
      return null;
    }
    return cause;
  }
}
