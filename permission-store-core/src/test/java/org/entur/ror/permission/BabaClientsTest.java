package org.entur.ror.permission;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.entur.ror.permission.BabaException.Kind;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;

class BabaClientsTest {

  private static final AuthenticatedUser USER =
    new AuthenticatedUser.AuthenticatedUserBuilder()
      .withSubject("s1")
      .withIssuer("https://example.org/")
      .build();

  /** Fails with a server error for the first {@code failures} calls, then answers. Counts the calls. */
  private static class FlakyClient implements BabaClient {

    private final int failures;
    int calls;

    FlakyClient(int failures) {
      this.failures = failures;
    }

    @Override
    public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
      if (++calls <= failures) {
        throw BabaException.forStatus(503);
      }
      RoleAssignment roleAssignment = new RoleAssignment();
      roleAssignment.r = "viewer";
      return List.of(roleAssignment);
    }

    @Override
    public BabaUser user(AuthenticatedUser user) {
      throw new UnsupportedOperationException();
    }
  }

  @Test
  void aServerErrorIsTriedOnceMoreAndTheAnswerIsKept() {
    FlakyClient transport = new FlakyClient(1);
    BabaClient client = BabaClients.standard(transport);

    for (int i = 0; i < 5; i++) {
      assertEquals("viewer", client.roleAssignments(USER).get(0).r);
    }

    assertEquals(2, transport.calls);
  }

  @Test
  void twoServerErrorsAreAServerErrorAndTheFailureIsKept() {
    FlakyClient transport = new FlakyClient(10);
    BabaClient client = BabaClients.standard(transport);

    for (int i = 0; i < 3; i++) {
      BabaException e = assertThrows(
        BabaException.class,
        () -> client.roleAssignments(USER)
      );
      assertEquals(Kind.SERVER_ERROR, e.kind());
    }

    assertEquals(2, transport.calls);
  }

  @Test
  void aBaseUrlLosesItsTrailingSlashes() {
    assertEquals(
      "https://baba/users",
      BabaClients.withoutTrailingSlashes("https://baba/users//")
    );
    assertEquals("", BabaClients.withoutTrailingSlashes("/"));
    assertEquals("/users", BabaClients.withoutTrailingSlashes("/users"));
  }
}
