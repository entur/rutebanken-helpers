package org.entur.ror.permission;

import com.github.benmanes.caffeine.cache.AsyncCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import org.rutebanken.helper.organisation.RoleAssignment;

/**
 * Keeps the answers of a {@link BabaClient}, so that a burst of calls (a page, a batch, a filter over a collection) is one
 * question, and callers that ask about one user at the same time wait for one call.
 * <p>
 * A {@link BabaException} is kept for {@code failureTtl}, which is normally short, so that an outage is not a storm of
 * calls; the same kind and status are thrown again. Any other exception is a bug and is not kept. An answer is never used
 * after its time has run out. The cache is bounded by {@code maxEntries} for each question.
 * <p>
 * Callers that ask about one user wait for the call of the first, however long it takes: the delegate must return or throw
 * in a bounded time.
 */
public final class CachingBabaClient implements BabaClient {

  private static final Duration LONGEST = Duration.ofDays(1);

  /** An answer or the failure, whichever the call gave. */
  private record Outcome<T>(T value, BabaException failure) {
    T recalled() {
      if (failure == null) {
        return value;
      }
      throw new BabaException(
        failure.kind(),
        "failed in a recent call: " + failure.getMessage(),
        failure.status().orElse(0),
        failure
      );
    }
  }

  private final BabaClient delegate;
  private final AsyncCache<AuthenticatedUser, Outcome<List<RoleAssignment>>> roleAssignments;
  private final AsyncCache<AuthenticatedUser, Outcome<BabaUser>> users;

  public CachingBabaClient(
    BabaClient delegate,
    Duration ttl,
    Duration failureTtl,
    long maxEntries
  ) {
    this(delegate, ttl, failureTtl, maxEntries, Ticker.systemTicker());
  }

  CachingBabaClient(
    BabaClient delegate,
    Duration ttl,
    Duration failureTtl,
    long maxEntries,
    Ticker ticker
  ) {
    Objects.requireNonNull(delegate, "delegate");
    Objects.requireNonNull(ttl, "ttl");
    Objects.requireNonNull(failureTtl, "failureTtl");
    Objects.requireNonNull(ticker, "ticker");
    if (
      ttl.isNegative() ||
      ttl.compareTo(LONGEST) > 0 ||
      failureTtl.isNegative() ||
      failureTtl.compareTo(LONGEST) > 0
    ) {
      throw new IllegalArgumentException(
        "an answer is kept for at most a day, and not for a negative time"
      );
    }
    if (maxEntries < 1) {
      throw new IllegalArgumentException("room for at least one entry");
    }
    this.delegate = delegate;
    this.roleAssignments = newCache(ttl, failureTtl, maxEntries, ticker);
    this.users = newCache(ttl, failureTtl, maxEntries, ticker);
  }

  private static <T> AsyncCache<AuthenticatedUser, Outcome<T>> newCache(
    Duration ttl,
    Duration failureTtl,
    long maxEntries,
    Ticker ticker
  ) {
    return Caffeine
      .newBuilder()
      .maximumSize(maxEntries)
      .ticker(ticker)
      .executor(Runnable::run)
      .expireAfter(
        new Expiry<AuthenticatedUser, Outcome<T>>() {
          @Override
          public long expireAfterCreate(
            AuthenticatedUser key,
            Outcome<T> value,
            long currentTime
          ) {
            return (value.failure() == null ? ttl : failureTtl).toNanos();
          }

          @Override
          public long expireAfterUpdate(
            AuthenticatedUser key,
            Outcome<T> value,
            long currentTime,
            long currentDuration
          ) {
            return currentDuration;
          }

          @Override
          public long expireAfterRead(
            AuthenticatedUser key,
            Outcome<T> value,
            long currentTime,
            long currentDuration
          ) {
            return currentDuration;
          }
        }
      )
      .buildAsync();
  }

  @Override
  public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
    return lookup(roleAssignments, user, delegate::roleAssignments);
  }

  @Override
  public BabaUser user(AuthenticatedUser user) {
    return lookup(users, user, delegate::user);
  }

  /**
   * The first caller for a user puts an unfinished future in the cache and makes the call itself, outside the cache, so a
   * slow call holds up nobody but the callers that ask about the same user. They wait for that future. A call that ends in a
   * bug completes the future with the bug, which Caffeine removes from the cache, so the next call asks again. A call that
   * ends because its thread was interrupted says nothing about Baba, so the callers that wait for it ask again.
   */
  private static <T> T lookup(
    AsyncCache<AuthenticatedUser, Outcome<T>> cache,
    AuthenticatedUser user,
    Function<AuthenticatedUser, T> call
  ) {
    while (true) {
      CompletableFuture<Outcome<T>> mine = new CompletableFuture<>();
      CompletableFuture<Outcome<T>> stored = cache.get(
        user,
        (key, executor) -> mine
      );
      if (stored != mine) {
        try {
          return await(stored);
        } catch (Abandoned abandoned) {
          continue;
        }
      }
      try {
        T answer = Objects.requireNonNull(
          call.apply(user),
          "Baba gave no answer"
        );
        mine.complete(new Outcome<>(answer, null));
        return answer;
      } catch (BabaException e) {
        if (Thread.currentThread().isInterrupted()) {
          cache.asMap().remove(user, mine);
          mine.completeExceptionally(new Abandoned());
        } else {
          mine.complete(new Outcome<>(null, e));
        }
        throw e;
      } catch (Throwable e) {
        // whatever the call throws, the future is completed: a future left open parks every later caller for this user
        mine.completeExceptionally(e);
        throw e;
      }
    }
  }

  /** Tells the waiters of a call that ended with its thread interrupted to ask again; never thrown to a caller. */
  private static final class Abandoned extends RuntimeException {

    Abandoned() {
      super(null, null, false, false);
    }
  }

  private static <T> T await(CompletableFuture<Outcome<T>> future) {
    try {
      return future.get().recalled();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new BabaException(
        BabaException.Kind.UNREACHABLE,
        "interrupted while waiting for Baba",
        e
      );
    } catch (ExecutionException | CompletionException e) {
      if (e.getCause() instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (e.getCause() instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("the call to Baba failed", e.getCause());
    }
  }
}
