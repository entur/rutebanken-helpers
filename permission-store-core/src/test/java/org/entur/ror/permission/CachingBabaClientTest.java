package org.entur.ror.permission;

import static org.junit.jupiter.api.Assertions.*;

import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;

class CachingBabaClientTest {

  private static final Duration TTL = Duration.ofSeconds(10);
  private static final Duration FAILURE_TTL = Duration.ofSeconds(2);

  private static AuthenticatedUser user(String subject) {
    return new AuthenticatedUser.AuthenticatedUserBuilder()
      .withSubject(subject)
      .withIssuer("https://example.org/")
      .build();
  }

  private static RoleAssignment role(String r) {
    RoleAssignment roleAssignment = new RoleAssignment();
    roleAssignment.r = r;
    return roleAssignment;
  }

  /** A client that counts its calls and answers with what the test says. */
  private static class FakeClient implements BabaClient {

    final AtomicInteger roleCalls = new AtomicInteger();
    final AtomicInteger userCalls = new AtomicInteger();
    volatile RuntimeException failure;
    volatile CountDownLatch hold;
    volatile String holdFor = "a";
    volatile boolean answerNothing;
    volatile boolean failWhenInterrupted;

    @Override
    public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
      roleCalls.incrementAndGet();
      CountDownLatch latch = hold;
      if (latch != null && user.subject().equals(holdFor)) {
        try {
          latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          if (failWhenInterrupted) {
            throw new BabaException(
              BabaException.Kind.UNREACHABLE,
              "interrupted"
            );
          }
        }
      }
      if (failure != null) throw failure;
      if (answerNothing) return null;
      return List.of(role("role-of-" + user.subject()));
    }

    @Override
    public BabaUser user(AuthenticatedUser user) {
      userCalls.incrementAndGet();
      if (failure != null) throw failure;
      BabaUser babaUser = new BabaUser();
      babaUser.username = user.subject();
      return babaUser;
    }
  }

  private static class FakeTicker implements Ticker {

    private volatile long nanos;

    @Override
    public long read() {
      return nanos;
    }

    void advance(Duration d) {
      nanos += d.toNanos();
    }
  }

  private final List<Thread> poolThreads = new CopyOnWriteArrayList<>();
  private final FakeClient fake = new FakeClient();
  private final FakeTicker ticker = new FakeTicker();
  private final CachingBabaClient client = new CachingBabaClient(
    fake,
    TTL,
    FAILURE_TTL,
    100,
    ticker
  );

  @AfterEach
  void clearInterrupt() {
    Thread.interrupted();
  }

  @Test
  void asksOnceWithinTheTtlAndAgainAfterIt() {
    assertEquals("role-of-a", client.roleAssignments(user("a")).get(0).r);
    ticker.advance(TTL.minusSeconds(1));
    client.roleAssignments(user("a"));
    assertEquals(1, fake.roleCalls.get());

    ticker.advance(Duration.ofSeconds(2));
    client.roleAssignments(user("a"));
    assertEquals(2, fake.roleCalls.get());
  }

  @Test
  void keepsUsersApart() {
    client.roleAssignments(user("a"));
    client.roleAssignments(user("b"));
    assertEquals(2, fake.roleCalls.get());
  }

  @Test
  void keepsAFailureForTheFailureTtlOnly() {
    fake.failure =
      new BabaException(
        BabaException.Kind.SERVER_ERROR,
        "Baba answered 503",
        503,
        null
      );

    BabaException first = assertThrows(
      BabaException.class,
      () -> client.roleAssignments(user("a"))
    );
    BabaException second = assertThrows(
      BabaException.class,
      () -> client.roleAssignments(user("a"))
    );
    assertEquals(1, fake.roleCalls.get());
    assertEquals(BabaException.Kind.SERVER_ERROR, first.kind());
    assertEquals(BabaException.Kind.SERVER_ERROR, second.kind());
    assertEquals(503, second.status().orElseThrow());
    assertNotSame(first, second);

    ticker.advance(FAILURE_TTL.minusMillis(1));
    assertThrows(BabaException.class, () -> client.roleAssignments(user("a")));
    assertEquals(1, fake.roleCalls.get());

    ticker.advance(Duration.ofMillis(2));
    fake.failure = null;
    assertEquals("role-of-a", client.roleAssignments(user("a")).get(0).r);
    assertEquals(2, fake.roleCalls.get());
  }

  @Test
  void aFailureForOneUserDoesNotTouchAnother() {
    fake.failure = new BabaException(BabaException.Kind.TIMEOUT, "slow");
    assertThrows(BabaException.class, () -> client.roleAssignments(user("a")));
    fake.failure = null;
    assertEquals("role-of-b", client.roleAssignments(user("b")).get(0).r);
  }

  @Test
  void aBugIsNotKept() {
    fake.failure = new IllegalStateException("bug");
    assertThrows(
      IllegalStateException.class,
      () -> client.roleAssignments(user("a"))
    );
    assertThrows(
      IllegalStateException.class,
      () -> client.roleAssignments(user("a"))
    );
    assertEquals(2, fake.roleCalls.get());
  }

  @Test
  void usersAreKeptToo() {
    assertEquals("a", client.user(user("a")).username);
    client.user(user("a"));
    assertEquals(1, fake.userCalls.get());
    ticker.advance(TTL.plusSeconds(1));
    client.user(user("a"));
    assertEquals(2, fake.userCalls.get());
  }

  @Test
  void callersThatArriveTogetherShareOneLookup() throws Exception {
    fake.hold = new CountDownLatch(1);
    ExecutorService pool = newPool(8);
    try {
      CountDownLatch started = new CountDownLatch(8);
      List<Future<List<RoleAssignment>>> answers = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        answers.add(
          pool.submit(() -> {
            started.countDown();
            return client.roleAssignments(user("a"));
          })
        );
      }
      assertTrue(started.await(5, TimeUnit.SECONDS));
      await(() -> fake.roleCalls.get() == 1);
      awaitWaitersParked();
      assertEquals(1, fake.roleCalls.get());

      fake.hold.countDown();
      for (Future<List<RoleAssignment>> answer : answers) {
        assertEquals("role-of-a", answer.get(5, TimeUnit.SECONDS).get(0).r);
      }
      assertEquals(1, fake.roleCalls.get());
    } finally {
      fake.hold.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void aWaiterSeesTheBugOfTheCallThatItWaitedFor() throws Exception {
    fake.hold = new CountDownLatch(1);
    fake.failure = new IllegalStateException("bug");
    ExecutorService pool = newPool(2);
    try {
      Future<List<RoleAssignment>> leader = pool.submit(() ->
        client.roleAssignments(user("a"))
      );
      await(() -> fake.roleCalls.get() == 1);
      Future<List<RoleAssignment>> waiter = pool.submit(() ->
        client.roleAssignments(user("a"))
      );
      awaitWaitersParked();

      fake.hold.countDown();
      for (Future<List<RoleAssignment>> answer : List.of(leader, waiter)) {
        ExecutionException e = assertThrows(
          ExecutionException.class,
          () -> answer.get(5, TimeUnit.SECONDS)
        );
        assertInstanceOf(IllegalStateException.class, e.getCause());
        assertEquals("bug", e.getCause().getMessage());
      }

      fake.failure = null;
      assertEquals("role-of-a", client.roleAssignments(user("a")).get(0).r);
      assertEquals(2, fake.roleCalls.get());
    } finally {
      fake.hold.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void aFailureOfAnInterruptedCallIsNotKept() {
    fake.failure = new BabaException(BabaException.Kind.TIMEOUT, "interrupted");
    Thread.currentThread().interrupt();
    try {
      BabaException e = assertThrows(
        BabaException.class,
        () -> client.roleAssignments(user("a"))
      );
      assertEquals("interrupted", e.getMessage());
    } finally {
      assertTrue(Thread.interrupted());
    }

    fake.failure = null;
    assertEquals("role-of-a", client.roleAssignments(user("a")).get(0).r);
    assertEquals(2, fake.roleCalls.get());
  }

  /** A waiter must not stay parked behind a leader that was interrupted, and nothing of that call is kept. */
  @Test
  void aWaiterIsReleasedWhenTheLeaderIsInterruptedAndNothingIsKept()
    throws Exception {
    fake.hold = new CountDownLatch(1);
    fake.failWhenInterrupted = true;
    ExecutorService pool = newPool(2);
    try {
      Thread[] leaderThread = new Thread[1];
      pool.submit(() -> {
        leaderThread[0] = Thread.currentThread();
        return client.roleAssignments(user("a"));
      });
      await(() -> fake.roleCalls.get() == 1);
      Future<List<RoleAssignment>> waiter = pool.submit(() ->
        client.roleAssignments(user("a"))
      );
      awaitWaitersParked();

      leaderThread[0].interrupt();
      assertInstanceOf(
        BabaException.class,
        assertThrows(
          ExecutionException.class,
          () -> waiter.get(5, TimeUnit.SECONDS)
        )
          .getCause()
      );

      fake.hold.countDown();
      assertEquals("role-of-a", client.roleAssignments(user("a")).get(0).r);
      assertEquals(2, fake.roleCalls.get());
    } finally {
      fake.hold.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void aWaiterThatIsInterruptedGetsABabaException() throws Exception {
    fake.hold = new CountDownLatch(1);
    ExecutorService pool = newPool(2);
    try {
      Future<List<RoleAssignment>> leader = pool.submit(() ->
        client.roleAssignments(user("a"))
      );
      await(() -> fake.roleCalls.get() == 1);
      Thread[] waiterThread = new Thread[1];
      Future<Boolean> waiter = pool.submit(() -> {
        waiterThread[0] = Thread.currentThread();
        try {
          client.roleAssignments(user("a"));
          return false;
        } catch (BabaException e) {
          assertEquals(BabaException.Kind.UNREACHABLE, e.kind());
          return Thread.currentThread().isInterrupted();
        }
      });
      awaitWaitersParked();

      waiterThread[0].interrupt();
      assertTrue(waiter.get(5, TimeUnit.SECONDS));

      fake.hold.countDown();
      assertEquals("role-of-a", leader.get(5, TimeUnit.SECONDS).get(0).r);
    } finally {
      fake.hold.countDown();
      pool.shutdownNow();
    }
  }

  @Test
  void noAnswerIsNotKept() {
    fake.answerNothing = true;
    assertThrows(
      NullPointerException.class,
      () -> client.roleAssignments(user("a"))
    );

    fake.answerNothing = false;
    assertEquals("role-of-a", client.roleAssignments(user("a")).get(0).r);
    assertEquals(2, fake.roleCalls.get());
  }

  private ExecutorService newPool(int size) {
    return Executors.newFixedThreadPool(
      size,
      runnable -> {
        Thread thread = new Thread(runnable);
        poolThreads.add(thread);
        return thread;
      }
    );
  }

  /** Waits until every thread of the pools is parked, that is, until the callers that arrived are waiting for the lookup. */
  private void awaitWaitersParked() throws InterruptedException {
    await(() -> poolThreads.stream().allMatch(CachingBabaClientTest::isParked));
  }

  private static void await(BooleanSupplier condition)
    throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!condition.getAsBoolean()) {
      assertTrue(System.nanoTime() < deadline, "condition not met in time");
      Thread.sleep(10);
    }
  }

  private static boolean isParked(Thread thread) {
    Thread.State state = thread.getState();
    return (
      state == Thread.State.WAITING ||
      state == Thread.State.TIMED_WAITING ||
      state == Thread.State.BLOCKED
    );
  }

  @Test
  void aHeldLookupDoesNotDelayOtherUsers() throws Exception {
    fake.hold = new CountDownLatch(1);
    ExecutorService held = newPool(1);
    ExecutorService others = newPool(16);
    try {
      Future<List<RoleAssignment>> heldAnswer = held.submit(() ->
        client.roleAssignments(user("a"))
      );
      await(() -> fake.roleCalls.get() == 1);

      List<Future<List<RoleAssignment>>> answers = new ArrayList<>();
      for (int i = 0; i < 64; i++) {
        String subject = "other-" + i;
        answers.add(others.submit(() -> client.roleAssignments(user(subject))));
      }
      for (int i = 0; i < 64; i++) {
        assertEquals(
          "role-of-other-" + i,
          answers.get(i).get(2, TimeUnit.SECONDS).get(0).r
        );
      }
      assertFalse(heldAnswer.isDone());

      fake.hold.countDown();
      assertEquals("role-of-a", heldAnswer.get(5, TimeUnit.SECONDS).get(0).r);
    } finally {
      fake.hold.countDown();
      held.shutdownNow();
      others.shutdownNow();
    }
  }

  @SuppressWarnings("unchecked")
  private static <T extends Throwable> RuntimeException sneaky(Throwable t)
    throws T {
    throw (T) t;
  }

  @Test
  void aCheckedThrowableFromTheCallDoesNotLeaveTheNextCallWaiting() {
    AtomicInteger calls = new AtomicInteger();
    CachingBabaClient caching = new CachingBabaClient(
      new BabaClient() {
        @Override
        public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
          if (calls.incrementAndGet() == 1) {
            throw CachingBabaClientTest.<RuntimeException>sneaky(
              new java.io.IOException("a checked throwable")
            );
          }
          return List.of(role("r"));
        }

        @Override
        public BabaUser user(AuthenticatedUser user) {
          return new BabaUser();
        }
      },
      TTL,
      FAILURE_TTL,
      10
    );

    assertThrows(
      java.io.IOException.class,
      () -> caching.roleAssignments(user("a"))
    );

    assertTimeoutPreemptively(
      Duration.ofSeconds(2),
      () -> assertEquals(1, caching.roleAssignments(user("a")).size())
    );
    assertEquals(2, calls.get());
  }

  @Test
  void anAnswerIsKeptForAtMostADay() {
    assertThrows(
      IllegalArgumentException.class,
      () -> new CachingBabaClient(null, Duration.ofDays(2), TTL, 10)
    );
    assertThrows(
      IllegalArgumentException.class,
      () -> new CachingBabaClient(null, TTL, Duration.ofDays(2), 10)
    );
    assertThrows(
      IllegalArgumentException.class,
      () -> new CachingBabaClient(null, Duration.ofSeconds(-1), TTL, 10)
    );
  }
}
