package org.entur.ror.permission;

import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.slf4j.LoggerFactory;

class BabaWireFormatTest {

  private static BabaException.Kind kindOf(Runnable action) {
    return assertThrows(BabaException.class, action::run).kind();
  }

  @Test
  void anArrayOfRoleAssignments() {
    List<RoleAssignment> roles = BabaWireFormat.roleAssignments(
      200,
      """
      [{"r":"viewer","o":"RB","e":{"StopPlace":["!tramStop"]}},{"r":"editor","o":"RB","z":"01"}]
      """
    );
    assertEquals(2, roles.size());
    assertEquals("viewer", roles.get(0).r);
    assertEquals("RB", roles.get(0).o);
    assertEquals(List.of("!tramStop"), roles.get(0).e.get("StopPlace"));
    assertEquals("01", roles.get(1).z);
  }

  @Test
  void aFieldThatIsNotKnownGrantsNothing() {
    List<RoleAssignment> roles = BabaWireFormat.roleAssignments(
      200,
      "[{\"r\":\"viewer\",\"o\":\"RB\",\"validUntil\":\"2027-01-01\"},{\"r\":\"editor\",\"o\":\"RB\"}]"
    );
    assertEquals(List.of("editor"), roles.stream().map(r -> r.r).toList());
  }

  @Test
  void ignoringUnknownFieldsKeepsTheAssignmentAndDoesNotWarn() {
    Logger logger = (Logger) LoggerFactory.getLogger(BabaWireFormat.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    List<RoleAssignment> roles;
    try {
      roles =
        BabaWireFormat.roleAssignments(
          200,
          "[{\"r\":\"viewer\",\"o\":\"RB\",\"validUntil\":\"2027-01-01\"},{\"r\":\"editor\",\"o\":\"RB\"}]",
          BabaWireFormat.UnknownFields.IGNORE
        );
    } finally {
      logger.detachAppender(appender);
    }
    assertEquals(
      List.of("viewer", "editor"),
      roles.stream().map(r -> r.r).toList()
    );
    assertEquals(
      0,
      appender.list
        .stream()
        .filter(event -> event.getLevel() == Level.WARN)
        .count()
    );
  }

  @Test
  void aNullTreatmentOfUnknownFieldsIsRefused() {
    assertThrows(
      NullPointerException.class,
      () ->
        BabaWireFormat.roleAssignments(
          200,
          "[{\"r\":\"viewer\",\"validUntil\":\"2027-01-01\"}]",
          null
        )
    );
  }

  @Test
  void theTwoArgumentFormDropsAndDropIsTheExplicitDefault() {
    String body =
      "[{\"r\":\"viewer\",\"validUntil\":\"2027-01-01\"},{\"r\":\"editor\"}]";
    assertEquals(
      List.of("editor"),
      BabaWireFormat.roleAssignments(200, body).stream().map(r -> r.r).toList()
    );
    assertEquals(
      List.of("editor"),
      BabaWireFormat
        .roleAssignments(
          200,
          body,
          BabaWireFormat.UnknownFields.DROP_ASSIGNMENT
        )
        .stream()
        .map(r -> r.r)
        .toList()
    );
  }

  @Test
  void theWarningForAnUnknownFieldNamesTheFieldAndNotTheValues() {
    Logger logger = (Logger) LoggerFactory.getLogger(BabaWireFormat.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      BabaWireFormat.roleAssignments(
        200,
        "[{\"r\":\"secretrole\",\"o\":\"secretorg\",\"validUntil\":\"secretdate\"}]"
      );
    } finally {
      logger.detachAppender(appender);
    }
    List<ILoggingEvent> warnings = appender.list
      .stream()
      .filter(event -> event.getLevel() == Level.WARN)
      .toList();
    assertEquals(1, warnings.size());
    String message = warnings.get(0).getFormattedMessage();
    assertTrue(message.contains("validUntil"), message);
    assertFalse(message.contains("secret"), message);
  }

  @Test
  void theWarningIsOneLineAndCapped() {
    Logger logger = (Logger) LoggerFactory.getLogger(BabaWireFormat.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    String longName = "x".repeat(500);
    try {
      BabaWireFormat.roleAssignments(
        200,
        "[{\"r\":\"viewer\",\"bad\\nname \\u001b[31m\":1,\"" +
        longName +
        "\":1,\"f3\":1,\"f4\":1,\"f5\":1,\"f6\":1,\"f7\":1}]"
      );
    } finally {
      logger.detachAppender(appender);
    }
    List<ILoggingEvent> warnings = appender.list
      .stream()
      .filter(event -> event.getLevel() == Level.WARN)
      .toList();
    assertEquals(1, warnings.size());
    String message = warnings.get(0).getFormattedMessage();
    assertFalse(message.contains("\n"), message);
    assertFalse(message.contains("\r"), message);
    assertFalse(message.contains("\u001b"), message);
    assertTrue(message.contains("bad?name"), message);
    assertFalse(message.contains("x".repeat(65)), message);
    assertTrue(message.contains("x".repeat(64)), message);
    assertFalse(message.contains("f6"), message);
    assertFalse(message.contains("f7"), message);
    assertTrue(message.contains("f5"), message);
  }

  @Test
  void emptyAnswers() {
    assertEquals(List.of(), BabaWireFormat.roleAssignments(200, "[]"));
    assertEquals(List.of(), BabaWireFormat.roleAssignments(204, ""));
  }

  @Test
  void aStreamOfObjectsIsNotAListOfRoleAssignments() {
    for (String body : List.of(
      "{\"r\":\"viewer\"}",
      "{\"r\":\"viewer\"}\n{\"r\":\"editor\"}\n"
    )) {
      assertEquals(
        BabaException.Kind.BAD_RESPONSE,
        kindOf(() -> BabaWireFormat.roleAssignments(200, body)),
        body
      );
    }
  }

  @Test
  void aUserIsOneObjectOrAListOfOne() {
    assertEquals("u", BabaWireFormat.user("{\"username\":\"u\"}").username);
    assertEquals(
      BabaException.Kind.BAD_RESPONSE,
      kindOf(() ->
        BabaWireFormat.user("{\"username\":\"u\"}\n{\"username\":\"v\"}\n")
      )
    );
    assertEquals(
      BabaException.Kind.BAD_RESPONSE,
      kindOf(() -> BabaWireFormat.user(""))
    );
  }

  @Test
  void noBodyIsNotAnAnswer() {
    assertEquals(
      BabaException.Kind.BAD_RESPONSE,
      kindOf(() -> BabaWireFormat.roleAssignments(200, "  "))
    );
  }

  @Test
  void answersThatAreNotRoleAssignments() {
    for (String body : List.of(
      "not json",
      "[1]",
      "[{\"o\":\"RB\"}]",
      "[{\"r\":1}]",
      "[{\"r\":\"viewer\",\"o\":1}]",
      "[{\"r\":\"viewer\",\"e\":[]}]",
      "[{\"r\":\"viewer\",\"e\":{\"StopPlace\":\"x\"}}]",
      "[{\"r\":\"viewer\",\"e\":{\"StopPlace\":[1]}}]",
      "[{\"r\":\"viewer\",\"z\":\"01\",\"z\":null}]",
      "{\"r\":\"viewer\",\"z\":\"01\",\"z\":null}\n{\"r\":\"editor\"}",
      "[{\"r\":\"viewer\"}] garbage",
      "[{\"r\":\"viewer\"}]\n[{\"r\":\"editor\"}]",
      "{\"r\":\"viewer\"} garbage"
    )) {
      assertEquals(
        BabaException.Kind.BAD_RESPONSE,
        kindOf(() -> BabaWireFormat.roleAssignments(200, body)),
        body
      );
    }
  }

  @Test
  void aFailureDoesNotCarryTheBody() {
    BabaException e = assertThrows(
      BabaException.class,
      () ->
        BabaWireFormat.roleAssignments(
          200,
          "[{\"r\":\"viewer\",\"o\":\"secretorg\",\"e\":[]}]"
        )
    );
    assertFalse(String.valueOf(e.getMessage()).contains("secret"));
    for (
      Throwable cause = e.getCause();
      cause != null;
      cause = cause.getCause()
    ) {
      assertFalse(String.valueOf(cause.getMessage()).contains("secret"));
    }
    BabaException notJson = assertThrows(
      BabaException.class,
      () -> BabaWireFormat.roleAssignments(200, "[secretbody")
    );
    assertFalse(String.valueOf(notJson.getMessage()).contains("secret"));
    for (
      Throwable cause = notJson.getCause();
      cause != null;
      cause = cause.getCause()
    ) {
      assertFalse(String.valueOf(cause.getMessage()).contains("secret"));
    }
  }

  @Test
  void aDuplicatedFieldOrTextAfterTheAnswerDoesNotCarryTheBody() {
    String[] bodies = {
      "[{\"r\":\"secretrole\",\"z\":\"secretzone\",\"z\":null}]",
      "[{\"r\":\"secretrole\"}] secrettext",
      "{\"r\":\"secretrole\",\"r\":\"secretrole\"}\n",
    };
    for (String body : bodies) {
      BabaException e = assertThrows(
        BabaException.class,
        () -> BabaWireFormat.roleAssignments(200, body)
      );
      assertEquals(BabaException.Kind.BAD_RESPONSE, e.kind());
      assertNull(e.getCause());
      assertFalse(String.valueOf(e.getMessage()).contains("secret"));
    }
  }

  @Test
  void theBodyOfARequestHoldsTheClaims() {
    AuthenticatedUser user = new AuthenticatedUser.AuthenticatedUserBuilder()
      .withSubject("s1")
      .withIssuer("https://example.org/")
      .withOrganisationId(7)
      .build();
    String body = BabaWireFormat.requestBody(user);
    assertTrue(body.contains("\"subject\":\"s1\""), body);
    assertTrue(body.contains("\"organisationId\":7"), body);
    assertTrue(body.contains("\"issuer\":\"https://example.org/\""), body);
  }

  @Test
  void exactlyOneUser() {
    BabaUser user = BabaWireFormat.user(
      "[{\"username\":\"kari\",\"isClient\":false,\"contactDetails\":{\"firstName\":\"Kari\",\"lastName\":\"Nordmann\",\"email\":\"k@example.org\"},\"other\":1}]"
    );
    assertEquals("kari", user.username);
    assertEquals("Kari", user.contactDetails.firstName);
  }

  @Test
  void aUserThatIsNotAnObjectIsNotAnAnswer() {
    for (String body : List.of("[null]", "[1]", "[\"kari\"]", "[[]]")) {
      assertEquals(
        BabaException.Kind.BAD_RESPONSE,
        kindOf(() -> BabaWireFormat.user(body)),
        body
      );
    }
  }

  @Test
  void aUserWithTheSameFieldTwiceIsNotAnAnswer() {
    assertEquals(
      BabaException.Kind.BAD_RESPONSE,
      kindOf(() ->
        BabaWireFormat.user("[{\"username\":\"a\",\"username\":\"b\"}]")
      )
    );
  }

  @Test
  void noUserOrManyUsersIsNotAnAnswer() {
    assertEquals(
      BabaException.Kind.BAD_RESPONSE,
      kindOf(() -> BabaWireFormat.user("[]"))
    );
    assertEquals(
      BabaException.Kind.BAD_RESPONSE,
      kindOf(() ->
        BabaWireFormat.user("[{\"username\":\"a\"},{\"username\":\"b\"}]")
      )
    );
  }

  /**
   * In DROP_ASSIGNMENT mode, a role assignment with a field that is not r, o, z or e is dropped, so a field added to
   * RoleAssignment would take the access of every assignment from the users of this reader (in IGNORE mode its limit
   * would not be applied). This fails first.
   */
  @Test
  void theFieldsOfARoleAssignmentAreTheOnesTheReaderKnows() {
    RoleAssignment roleAssignment = new RoleAssignment();
    roleAssignment.r = "viewer";
    roleAssignment.o = "RB";
    roleAssignment.z = "01";
    roleAssignment.e = java.util.Map.of("StopPlace", List.of("x"));

    java.util.Set<String> written = new java.util.TreeSet<>(
      tools.jackson.databind.json.JsonMapper
        .builder()
        .build()
        .valueToTree(roleAssignment)
        .propertyNames()
    );

    assertEquals(java.util.Set.of("r", "o", "z", "e"), written);
  }
}
