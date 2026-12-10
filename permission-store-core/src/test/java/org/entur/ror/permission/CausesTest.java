package org.entur.ror.permission;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import org.junit.jupiter.api.Test;

class CausesTest {

  @Test
  void findsTheFirstThrowableOfTheTypeInTheChain() {
    IOException io = new IOException("inner");
    RuntimeException outer = new IllegalStateException(
      new RuntimeException(io)
    );

    assertSame(io, Causes.find(outer, IOException.class));
    assertNull(Causes.find(outer, InterruptedException.class));
  }

  @Test
  void aChainThatLeadsBackToItselfEnds() {
    RuntimeException loop = new RuntimeException() {
      @Override
      public synchronized Throwable getCause() {
        return this;
      }
    };

    assertNull(Causes.find(loop, IOException.class));
  }
}
