package org.entur.ror.permission;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;

class RetryingBabaClientTest {

  private static final AuthenticatedUser USER =
    new AuthenticatedUser.AuthenticatedUserBuilder()
      .withSubject("s1")
      .withIssuer("https://example.org/")
      .build();

  private static BabaException failure(BabaException.Kind kind) {
    return new BabaException(kind, "failed: " + kind);
  }

  /** Answers what was queued: a failure is thrown, a role name is answered. Counts the calls. */
  private static class ScriptedClient implements BabaClient {

    final Queue<Object> script = new ArrayDeque<>();
    int calls;

    ScriptedClient then(Object outcome) {
      script.add(outcome);
      return this;
    }

    private Object next() {
      calls++;
      Object outcome = script.remove();
      if (outcome instanceof RuntimeException e) {
        throw e;
      }
      return outcome;
    }

    @Override
    public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
      RoleAssignment roleAssignment = new RoleAssignment();
      roleAssignment.r = (String) next();
      return List.of(roleAssignment);
    }

    @Override
    public BabaUser user(AuthenticatedUser user) {
      BabaUser babaUser = new BabaUser();
      babaUser.username = (String) next();
      return babaUser;
    }
  }

  @AfterEach
  void clearInterrupt() {
    Thread.interrupted();
  }

  @Test
  void aServerErrorIsTriedAgain() {
    ScriptedClient scripted = new ScriptedClient()
      .then(failure(BabaException.Kind.SERVER_ERROR))
      .then("viewer");
    assertEquals(
      "viewer",
      new RetryingBabaClient(scripted, 2).roleAssignments(USER).get(0).r
    );
    assertEquals(2, scripted.calls);
  }

  @Test
  void anUnreachableBabaIsTriedAgain() {
    ScriptedClient scripted = new ScriptedClient()
      .then(failure(BabaException.Kind.UNREACHABLE))
      .then(failure(BabaException.Kind.SERVER_ERROR))
      .then("viewer");
    assertEquals(
      "viewer",
      new RetryingBabaClient(scripted, 3).roleAssignments(USER).get(0).r
    );
    assertEquals(3, scripted.calls);
  }

  @Test
  void aTimeoutIsNotTriedAgain() {
    ScriptedClient scripted = new ScriptedClient()
      .then(failure(BabaException.Kind.TIMEOUT))
      .then("viewer");
    BabaException e = assertThrows(
      BabaException.class,
      () -> new RetryingBabaClient(scripted, 3).roleAssignments(USER)
    );
    assertEquals(BabaException.Kind.TIMEOUT, e.kind());
    assertEquals(1, scripted.calls);
  }

  @Test
  void theLastFailureIsThrownWhenTheAttemptsAreUsedUp() {
    ScriptedClient scripted = new ScriptedClient()
      .then(failure(BabaException.Kind.UNREACHABLE))
      .then(failure(BabaException.Kind.SERVER_ERROR));
    BabaException e = assertThrows(
      BabaException.class,
      () -> new RetryingBabaClient(scripted, 2).roleAssignments(USER)
    );
    assertEquals(BabaException.Kind.SERVER_ERROR, e.kind());
    assertEquals(2, scripted.calls);
  }

  @Test
  void aRefusedTokenIsTriedOnceMoreAndThatDoesNotUseUpAnAttempt() {
    ScriptedClient scripted = new ScriptedClient()
      .then(failure(BabaException.Kind.UNAUTHORIZED))
      .then("viewer");
    assertEquals(
      "viewer",
      new RetryingBabaClient(scripted, 1).roleAssignments(USER).get(0).r
    );
    assertEquals(2, scripted.calls);
  }

  @Test
  void aSecondRefusalIsThrown() {
    ScriptedClient scripted = new ScriptedClient()
      .then(failure(BabaException.Kind.UNAUTHORIZED))
      .then(failure(BabaException.Kind.UNAUTHORIZED));
    BabaException e = assertThrows(
      BabaException.class,
      () -> new RetryingBabaClient(scripted, 3).roleAssignments(USER)
    );
    assertEquals(BabaException.Kind.UNAUTHORIZED, e.kind());
    assertEquals(2, scripted.calls);
  }

  @Test
  void aRefusalAfterAServerErrorIsStillTriedOnceMore() {
    ScriptedClient scripted = new ScriptedClient()
      .then(failure(BabaException.Kind.SERVER_ERROR))
      .then(failure(BabaException.Kind.UNAUTHORIZED))
      .then("viewer");
    assertEquals(
      "viewer",
      new RetryingBabaClient(scripted, 2).roleAssignments(USER).get(0).r
    );
    assertEquals(3, scripted.calls);
  }

  @Test
  void theFreeRepeatAfterARefusalDoesNotWidenTheBoundOnOtherFailures() {
    ScriptedClient scripted = new ScriptedClient()
      .then(failure(BabaException.Kind.UNAUTHORIZED))
      .then(failure(BabaException.Kind.SERVER_ERROR))
      .then(failure(BabaException.Kind.SERVER_ERROR));
    BabaException e = assertThrows(
      BabaException.class,
      () -> new RetryingBabaClient(scripted, 2).roleAssignments(USER)
    );
    assertEquals(BabaException.Kind.SERVER_ERROR, e.kind());
    assertEquals(3, scripted.calls);
  }

  @Test
  void aRefusalThatComesAfterAServerErrorIsThrownTheSecondTime() {
    ScriptedClient scripted = new ScriptedClient()
      .then(failure(BabaException.Kind.SERVER_ERROR))
      .then(failure(BabaException.Kind.UNAUTHORIZED))
      .then(failure(BabaException.Kind.UNAUTHORIZED));
    BabaException e = assertThrows(
      BabaException.class,
      () -> new RetryingBabaClient(scripted, 2).roleAssignments(USER)
    );
    assertEquals(BabaException.Kind.UNAUTHORIZED, e.kind());
    assertEquals(3, scripted.calls);
  }

  @Test
  void otherFailuresAreNotTriedAgain() {
    for (BabaException.Kind kind : List.of(
      BabaException.Kind.CLIENT_ERROR,
      BabaException.Kind.BAD_RESPONSE
    )) {
      ScriptedClient scripted = new ScriptedClient().then(failure(kind));
      BabaException e = assertThrows(
        BabaException.class,
        () -> new RetryingBabaClient(scripted, 3).roleAssignments(USER)
      );
      assertEquals(kind, e.kind());
      assertEquals(1, scripted.calls);
    }
  }

  @Test
  void aBugIsNotTriedAgain() {
    ScriptedClient scripted = new ScriptedClient()
      .then(new IllegalStateException("bug"));
    assertThrows(
      IllegalStateException.class,
      () -> new RetryingBabaClient(scripted, 3).roleAssignments(USER)
    );
    assertEquals(1, scripted.calls);
  }

  @Test
  void usersAreTriedAgainToo() {
    ScriptedClient scripted = new ScriptedClient()
      .then(failure(BabaException.Kind.SERVER_ERROR))
      .then("kari");
    assertEquals(
      "kari",
      new RetryingBabaClient(scripted, 2).user(USER).username
    );
    assertEquals(2, scripted.calls);
  }

  @Test
  void atLeastOneAttempt() {
    assertThrows(
      IllegalArgumentException.class,
      () -> new RetryingBabaClient(new ScriptedClient(), 0)
    );
  }

  @Test
  void anInterruptedThreadIsNotTriedAgain() {
    for (BabaException.Kind kind : List.of(
      BabaException.Kind.TIMEOUT,
      BabaException.Kind.UNREACHABLE,
      BabaException.Kind.SERVER_ERROR,
      BabaException.Kind.UNAUTHORIZED
    )) {
      ScriptedClient scripted = new ScriptedClient() {
        @Override
        public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
          Thread.currentThread().interrupt();
          return super.roleAssignments(user);
        }
      }
        .then(failure(kind))
        .then("viewer");
      BabaException e = assertThrows(
        BabaException.class,
        () -> new RetryingBabaClient(scripted, 3).roleAssignments(USER)
      );
      assertEquals(kind, e.kind());
      assertEquals(1, scripted.calls, kind.toString());
      assertTrue(Thread.interrupted(), "the flag is kept: " + kind);
    }
  }

  @Test
  void aFailureCausedByAnInterruptionIsNotTriedAgainAndTheFlagIsRestored() {
    ScriptedClient scripted = new ScriptedClient()
      .then(
        new BabaException(
          BabaException.Kind.UNREACHABLE,
          "interrupted",
          new RuntimeException(new InterruptedException())
        )
      )
      .then("viewer");
    BabaException e = assertThrows(
      BabaException.class,
      () -> new RetryingBabaClient(scripted, 3).roleAssignments(USER)
    );
    assertEquals(BabaException.Kind.UNREACHABLE, e.kind());
    assertEquals(1, scripted.calls);
    assertTrue(Thread.interrupted());
  }
}
