package org.entur.ror.permission;

import java.util.List;
import java.util.function.Function;
import org.rutebanken.helper.organisation.RoleAssignment;

/**
 * Tries a {@link BabaClient} again when that can help, the same way for every transport: a server error and an
 * unreachable Baba are tried again, up to {@code attempts} calls in all; another failure is not, since Baba has said
 * what it says. A timeout is not tried again either: the call has already waited as long as the transport allows, and
 * a repeat would double the wait of the caller for an answer that is as likely not to come.
 * <p>
 * {@link BabaException.Kind#UNAUTHORIZED} means Baba refused the token. The transport has dropped it, so the call is made
 * once more, with a new token, and that does not use up an attempt. A second refusal is thrown.
 * <p>
 * An interrupted thread is not tried again: the failure is thrown with the interrupt flag set.
 * <p>
 * There is no wait between calls. Put a {@link CachingBabaClient} around this one, so that a failure that is left after the
 * repeats is kept for a short time.
 */
public final class RetryingBabaClient implements BabaClient {

  private static final int MAX_CAUSE_DEPTH = 10;

  private final BabaClient delegate;
  private final int attempts;

  public RetryingBabaClient(BabaClient delegate, int attempts) {
    if (attempts < 1) {
      throw new IllegalArgumentException("at least one attempt");
    }
    this.delegate = delegate;
    this.attempts = attempts;
  }

  @Override
  public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
    return retrying(user, delegate::roleAssignments);
  }

  @Override
  public BabaUser user(AuthenticatedUser user) {
    return retrying(user, delegate::user);
  }

  private <T> T retrying(
    AuthenticatedUser user,
    Function<AuthenticatedUser, T> call
  ) {
    BabaException last = null;
    boolean refused = false;
    int tried = 0;
    while (tried < attempts) {
      try {
        return call.apply(user);
      } catch (BabaException e) {
        if (interrupted(e)) {
          Thread.currentThread().interrupt();
          throw e;
        }
        switch (e.kind()) {
          case UNAUTHORIZED -> {
            if (refused) {
              throw e;
            }
            refused = true;
          }
          case SERVER_ERROR, UNREACHABLE -> {
            last = e;
            tried++;
          }
          default -> throw e;
        }
      }
    }
    throw last;
  }

  private static boolean interrupted(BabaException e) {
    if (Thread.currentThread().isInterrupted()) {
      return true;
    }
    Throwable cause = e.getCause();
    for (int depth = 0; cause != null && depth < MAX_CAUSE_DEPTH; depth++) {
      if (cause instanceof InterruptedException) {
        return true;
      }
      cause = cause.getCause();
    }
    return false;
  }
}
