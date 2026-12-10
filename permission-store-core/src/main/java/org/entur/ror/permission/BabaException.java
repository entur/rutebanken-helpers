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

  /**
   * The failure for a status that is not a success: 401 is {@link Kind#UNAUTHORIZED}, any other 4xx
   * {@link Kind#CLIENT_ERROR}, a 5xx {@link Kind#SERVER_ERROR}, and any other status {@link Kind#BAD_RESPONSE}.
   */
  public static BabaException forStatus(int status) {
    Kind kind;
    if (status == 401) {
      kind = Kind.UNAUTHORIZED;
    } else if (status >= 500 && status < 600) {
      kind = Kind.SERVER_ERROR;
    } else if (status >= 400 && status < 500) {
      kind = Kind.CLIENT_ERROR;
    } else {
      kind = Kind.BAD_RESPONSE;
    }
    return new BabaException(kind, "Baba answered " + status, status, null);
  }

  public Kind kind() {
    return kind;
  }

  public OptionalInt status() {
    return status == 0 ? OptionalInt.empty() : OptionalInt.of(status);
  }
}
