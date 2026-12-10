package org.entur.ror.permission;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class BabaExceptionTest {

  @Test
  void keepsKindStatusAndCause() {
    Throwable cause = new RuntimeException("x");
    BabaException e = new BabaException(
      BabaException.Kind.SERVER_ERROR,
      "Baba answered 503",
      503,
      cause
    );
    assertEquals(BabaException.Kind.SERVER_ERROR, e.kind());
    assertEquals(503, e.status().orElseThrow());
    assertSame(cause, e.getCause());
    assertEquals("Baba answered 503", e.getMessage());
  }

  @Test
  void hasNoStatusWhenNothingWasAnswered() {
    BabaException e = new BabaException(
      BabaException.Kind.TIMEOUT,
      "no answer in time"
    );
    assertTrue(e.status().isEmpty());
  }

  @Test
  void aStatusThatIsNotASuccessHasAKind() {
    assertForStatus(BabaException.Kind.UNAUTHORIZED, 401);
    assertForStatus(BabaException.Kind.CLIENT_ERROR, 400);
    assertForStatus(BabaException.Kind.CLIENT_ERROR, 403);
    assertForStatus(BabaException.Kind.CLIENT_ERROR, 499);
    assertForStatus(BabaException.Kind.SERVER_ERROR, 500);
    assertForStatus(BabaException.Kind.SERVER_ERROR, 599);
    assertForStatus(BabaException.Kind.BAD_RESPONSE, 302);
    assertForStatus(BabaException.Kind.BAD_RESPONSE, 600);
  }

  private static void assertForStatus(BabaException.Kind kind, int status) {
    BabaException e = BabaException.forStatus(status);
    assertEquals(kind, e.kind(), "status " + status);
    assertEquals(status, e.status().orElseThrow());
    assertEquals("Baba answered " + status, e.getMessage());
  }
}
