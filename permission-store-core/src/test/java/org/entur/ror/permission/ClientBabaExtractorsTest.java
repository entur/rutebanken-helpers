package org.entur.ror.permission;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class ClientBabaExtractorsTest {

  private static JwtAuthenticationToken token(String subject) {
    Jwt jwt = Jwt
      .withTokenValue("token")
      .header("alg", "none")
      .claims(claims ->
        claims.putAll(Map.of("sub", subject, "iss", "https://example.org/"))
      )
      .build();
    return new JwtAuthenticationToken(jwt);
  }

  private static class FixedClient implements BabaClient {

    AuthenticatedUser asked;
    BabaUser answer;

    @Override
    public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
      asked = user;
      RoleAssignment roleAssignment = new RoleAssignment();
      roleAssignment.r = "viewer";
      return List.of(roleAssignment);
    }

    @Override
    public BabaUser user(AuthenticatedUser user) {
      asked = user;
      return answer;
    }
  }

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void roleAssignmentsComeFromTheClient() {
    FixedClient client = new FixedClient();
    ClientBabaRoleAssignmentExtractor extractor =
      new ClientBabaRoleAssignmentExtractor(client);

    List<RoleAssignment> roles = extractor.getRoleAssignmentsForUser(
      token("s1")
    );

    assertEquals("viewer", roles.get(0).r);
    assertEquals("s1", client.asked.subject());
  }

  @Test
  void aCallerWithoutAJwtIsRefused() {
    ClientBabaRoleAssignmentExtractor extractor =
      new ClientBabaRoleAssignmentExtractor(new FixedClient());
    assertThrows(
      AccessDeniedException.class,
      () ->
        extractor.getRoleAssignmentsForUser(
          new TestingAuthenticationToken("u", "p")
        )
    );
  }

  @Test
  void aFailureOfBabaIsNotHidden() {
    BabaClient failing = new FixedClient() {
      @Override
      public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
        throw new BabaException(BabaException.Kind.TIMEOUT, "slow");
      }
    };
    ClientBabaRoleAssignmentExtractor extractor =
      new ClientBabaRoleAssignmentExtractor(failing);
    assertThrows(
      BabaException.class,
      () -> extractor.getRoleAssignmentsForUser(token("s1"))
    );
  }

  @Test
  void namesOfAPerson() {
    FixedClient client = new FixedClient();
    client.answer = new BabaUser();
    client.answer.username = "kari";
    client.answer.contactDetails = new BabaContactDetails();
    client.answer.contactDetails.firstName = "Kari";
    client.answer.contactDetails.lastName = "Nordmann";
    SecurityContextHolder.getContext().setAuthentication(token("s1"));

    ClientBabaUserInfoExtractor extractor = new ClientBabaUserInfoExtractor(
      client
    );

    assertEquals("Kari Nordmann", extractor.getPreferredName());
    assertEquals("kari", extractor.getPreferredUsername());
    assertEquals("s1", client.asked.subject());
  }

  @Test
  void namesOfAMachineClient() {
    FixedClient client = new FixedClient();
    client.answer = new BabaUser();
    client.answer.username = "ci";
    client.answer.isClient = true;
    SecurityContextHolder.getContext().setAuthentication(token("s1@clients"));

    ClientBabaUserInfoExtractor extractor = new ClientBabaUserInfoExtractor(
      client
    );

    assertEquals("ci (API Client)", extractor.getPreferredName());
    assertEquals("ci (API Client)", extractor.getPreferredUsername());
  }

  @Test
  void aPersonWithoutContactDetailsIsNamedByUsername() {
    FixedClient client = new FixedClient();
    client.answer = new BabaUser();
    client.answer.username = "kari";
    SecurityContextHolder.getContext().setAuthentication(token("s1"));

    assertEquals(
      "kari",
      new ClientBabaUserInfoExtractor(client).getPreferredName()
    );
  }

  @Test
  void noNamesWithoutAJwt() {
    FixedClient client = new FixedClient();
    ClientBabaUserInfoExtractor extractor = new ClientBabaUserInfoExtractor(
      client
    );
    assertNull(extractor.getPreferredName());
    assertNull(extractor.getPreferredUsername());
    assertNull(client.asked);
  }
}
