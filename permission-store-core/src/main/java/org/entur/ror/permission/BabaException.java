package org.entur.ror.permission;

import java.util.OptionalInt;

/**
 * Baba could not give an answer: it did not answer, answered an error, or answered what is not what was asked for.
 * The message never carries a token or the payload of the request.
 */
public class BabaException extends RuntimeException {

  public enum Kind {
    /** Baba refused the token of this service (HTTP 401). */
    UNAUTHORIZED,
    /** Baba refused the request (any other 4xx). Not worth trying again. */
    CLIENT_ERROR,
    /** Baba failed (5xx). */
    SERVER_ERROR,
    /** No complete answer in time, the body included. */
    TIMEOUT,
    /** Baba could not be reached, or the connection broke. */
    UNREACHABLE,
    /** An answer that is not a valid answer: no body, not JSON, not the expected shape. */
    BAD_RESPONSE,
  }

  private final Kind kind;
  private final int status;

  public BabaException(Kind kind, String message) {
    this(kind, message, 0, null);
  }

  public BabaException(Kind kind, String message, Throwable cause) {
    this(kind, message, 0, cause);
  }

  /** @param status the HTTP status Baba answered, or 0 if it answered none */
  public BabaException(Kind kind, String message, int status, Throwable cause) {
    super(message, cause);
    this.kind = kind;
    this.status = status;
  }

  public Kind kind() {
    return kind;
  }

  public OptionalInt status() {
    return status == 0 ? OptionalInt.empty() : OptionalInt.of(status);
  }
}
