package org.entur.ror.permission;

import java.util.ArrayList;
import java.util.List;

/** Walks the cause chain of a failure, for the adapters that must tell a timeout from a refused connection. */
public final class Causes {

  private static final int MAX_DEPTH = 20;

  private Causes() {}

  /** The throwable and its causes, the throwable first. Bounded, so that a chain that leads back to itself ends. */
  public static List<Throwable> chain(Throwable failure) {
    List<Throwable> chain = new ArrayList<>();
    for (
      Throwable t = failure;
      t != null && chain.size() < MAX_DEPTH;
      t = t.getCause()
    ) {
      chain.add(t);
    }
    return chain;
  }

  /** The first throwable of the chain that is a {@code type}, or null. */
  public static <X extends Throwable> X find(Throwable failure, Class<X> type) {
    for (Throwable t : chain(failure)) {
      if (type.isInstance(t)) {
        return type.cast(t);
      }
    }
    return null;
  }
}
