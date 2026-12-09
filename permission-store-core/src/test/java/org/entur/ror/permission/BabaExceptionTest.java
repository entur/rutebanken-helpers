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
}
