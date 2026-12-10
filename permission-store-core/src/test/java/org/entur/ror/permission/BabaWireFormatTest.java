package org.entur.ror.permission;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.entur.ror.permission.BabaException.Kind;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;

class BabaWireFormatTest {

  private static final String SECRET = "secret-4f1d";

  private static BabaException bad(Runnable read) {
    BabaException e = assertThrows(BabaException.class, read::run);
    assertEquals(Kind.BAD_RESPONSE, e.kind());
    assertFalse(e.getMessage().contains(SECRET), e.getMessage());
    return e;
  }

  @Test
  void anArrayOfRoleAssignments() {
    List<RoleAssignment> roles = BabaWireFormat.roleAssignments(
      200,
      "[{\"r\":\"viewer\",\"o\":\"RB\",\"z\":\"area\",\"e\":{\"StopPlace\":[\"bus\",\"!tram\"]}}]"
    );

    assertEquals(1, roles.size());
    assertEquals("viewer", roles.get(0).r);
    assertEquals("RB", roles.get(0).o);
    assertEquals("area", roles.get(0).z);
    assertEquals(List.of("bus", "!tram"), roles.get(0).e.get("StopPlace"));
  }

  @Test
  void noRoleAssignments() {
    assertEquals(List.of(), BabaWireFormat.roleAssignments(204, ""));
    assertEquals(List.of(), BabaWireFormat.roleAssignments(200, "[]"));
    bad(() -> BabaWireFormat.roleAssignments(200, ""));
  }

  @Test
  void aFieldThatIsNotKnownFailsTheWholeAnswer() {
    bad(() ->
      BabaWireFormat.roleAssignments(
        200,
        "[{\"r\":\"viewer\"},{\"r\":\"editor\",\"" + SECRET + "\":\"x\"}]"
      )
    );
  }

  @Test
  void anAnswerThatIsNotAListOfRoleAssignmentsIsABadResponse() {
    bad(() -> BabaWireFormat.roleAssignments(200, "{\"r\":\"viewer\"}"));
    bad(() -> BabaWireFormat.roleAssignments(200, SECRET + " is not json"));
    bad(() -> BabaWireFormat.roleAssignments(200, "[null]"));
    bad(() -> BabaWireFormat.roleAssignments(200, "[{\"o\":\"RB\"}]"));
  }

  @Test
  void theBodyOfARequestHoldsTheClaims() {
    AuthenticatedUser user = new AuthenticatedUser.AuthenticatedUserBuilder()
      .withSubject("subject-1")
      .withIssuer("https://example.org/")
      .build();

    String body = BabaWireFormat.requestBody(user);

    assertTrue(body.contains("subject-1"), body);
    assertTrue(body.contains("https://example.org/"), body);
  }

  @Test
  void aUserIsOneObjectOrAListOfOne() {
    String user = "{\"username\":\"kari\",\"isClient\":false}";

    assertEquals("kari", BabaWireFormat.user(user).username);
    assertEquals("kari", BabaWireFormat.user("[" + user + "]").username);
  }

  @Test
  void aUserIsReadEvenWithAFieldThatIsNotKnown() {
    assertEquals(
      "kari",
      BabaWireFormat.user("{\"username\":\"kari\",\"new\":1}").username
    );
  }

  @Test
  void anAnswerThatIsNotExactlyOneUserIsABadResponse() {
    bad(() -> BabaWireFormat.user(""));
    bad(() -> BabaWireFormat.user("[]"));
    bad(() -> BabaWireFormat.user("[{\"username\":\"a\"},{\"username\":\"b\"}]")
    );
    bad(() -> BabaWireFormat.user("\"" + SECRET + "\""));
    bad(() -> BabaWireFormat.user(SECRET + " is not json"));
  }
}
