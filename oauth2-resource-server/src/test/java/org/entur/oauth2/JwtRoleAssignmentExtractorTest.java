package org.entur.oauth2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

@SuppressWarnings("deprecation")
class JwtRoleAssignmentExtractorTest {

  private static JwtAuthenticationToken tokenWith(String claim, Object value) {
    Jwt jwt = Jwt
      .withTokenValue("token")
      .header("alg", "none")
      .claim("sub", "someone")
      .claim(claim, value)
      .issuedAt(Instant.now())
      .expiresAt(Instant.now().plusSeconds(60))
      .build();
    return new JwtAuthenticationToken(jwt);
  }

  private static JwtAuthenticationToken tokenWithoutRoles() {
    Jwt jwt = Jwt
      .withTokenValue("token")
      .header("alg", "none")
      .claim("sub", "someone")
      .build();
    return new JwtAuthenticationToken(jwt);
  }

  @Test
  void refusesAnAuthenticationThatIsNotAToken() {
    AnonymousAuthenticationToken anonymous = new AnonymousAuthenticationToken(
      "key",
      "anonymous",
      List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))
    );

    assertThrows(
      AccessDeniedException.class,
      () ->
        new JwtRoleAssignmentExtractor().getRoleAssignmentsForUser(anonymous)
    );
  }

  @Test
  void readsRoleAssignmentsThatAreJsonText() {
    JwtAuthenticationToken token = tokenWith(
      "role_assignments",
      List.of("{\"r\":\"editRouteData\",\"o\":\"AAA\"}")
    );

    List<RoleAssignment> roles = new JwtRoleAssignmentExtractor()
      .getRoleAssignmentsForUser(token);

    assertEquals(1, roles.size());
    assertEquals("editRouteData", roles.get(0).getRole());
    assertEquals("AAA", roles.get(0).getOrganisation());
  }

  @Test
  void turnsPermissionsIntoRolesOfTheAdminOrganisation() {
    JwtAuthenticationToken token = tokenWith(
      "permissions",
      List.of("viewAllRouteData", "adminEditRouteData")
    );

    List<RoleAssignment> roles = new JwtRoleAssignmentExtractor()
      .getRoleAssignmentsForUser(token);

    assertEquals(2, roles.size());
    assertTrue(roles.stream().allMatch(r -> "RB".equals(r.getOrganisation())));
    assertEquals("viewAllRouteData", roles.get(0).getRole());
  }

  @Test
  void theAdminOrganisationCanBeChosen() {
    JwtAuthenticationToken token = tokenWith(
      "permissions",
      List.of("adminEditRouteData")
    );

    List<RoleAssignment> roles = new JwtRoleAssignmentExtractor("XYZ")
      .getRoleAssignmentsForUser(token);

    assertEquals("XYZ", roles.get(0).getOrganisation());
  }

  @Test
  void roleAssignmentsComeBeforePermissions() {
    Jwt jwt = Jwt
      .withTokenValue("token")
      .header("alg", "none")
      .claim(
        "role_assignments",
        List.of("{\"r\":\"editRouteData\",\"o\":\"AAA\"}")
      )
      .claim("permissions", List.of("adminEditRouteData"))
      .build();

    List<RoleAssignment> roles = new JwtRoleAssignmentExtractor()
      .getRoleAssignmentsForUser(new JwtAuthenticationToken(jwt));

    assertEquals(1, roles.size());
    assertEquals("editRouteData", roles.get(0).getRole());
  }

  @Test
  void aTokenWithNoRolesHasNone() {
    assertTrue(
      new JwtRoleAssignmentExtractor()
        .getRoleAssignmentsForUser(tokenWithoutRoles())
        .isEmpty()
    );
  }

  @Test
  void refusesClaimsOfAnotherShape() {
    JwtRoleAssignmentExtractor extractor = new JwtRoleAssignmentExtractor();

    assertThrows(
      IllegalArgumentException.class,
      () ->
        extractor.getRoleAssignmentsForUser(
          tokenWith("role_assignments", "not a list")
        )
    );
    assertThrows(
      IllegalArgumentException.class,
      () ->
        extractor.getRoleAssignmentsForUser(
          tokenWith("permissions", "not a list")
        )
    );
  }

  @Test
  void refusesRoleAssignmentsThatAreNotJson() {
    JwtAuthenticationToken token = tokenWith(
      "role_assignments",
      List.of("{not json")
    );

    assertThrows(
      IllegalArgumentException.class,
      () -> new JwtRoleAssignmentExtractor().getRoleAssignmentsForUser(token)
    );
  }
}
