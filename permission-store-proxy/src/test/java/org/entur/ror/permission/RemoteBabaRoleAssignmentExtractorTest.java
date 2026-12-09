package org.entur.ror.permission;

import static org.entur.ror.permission.RemoteBabaTestSupport.*;
import static org.entur.ror.permission.StubBaba.reply;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.List;
import org.entur.ror.permission.BabaException.Kind;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.rutebanken.helper.organisation.RoleAssignmentExtractor;

class RemoteBabaRoleAssignmentExtractorTest {

  private static RemoteBabaRoleAssignmentExtractor extractor(
    Harness harness,
    java.time.Duration timeout
  ) {
    return new RemoteBabaRoleAssignmentExtractor(
      harness.webClient(),
      harness.stub.baseUrl(),
      timeout
    );
  }

  @Test
  void thePublicConstructorIsAnExtractorOverTheClient() throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(reply(200, JSON, ROLES));
      RoleAssignmentExtractor extractor = new RemoteBabaRoleAssignmentExtractor(
        harness.webClient(),
        harness.stub.baseUrl()
      );

      assertEquals(
        List.of("viewer"),
        roleNames(extractor.getRoleAssignmentsForUser(token(SUBJECT)))
      );
    }
  }

  @Test
  void theTypeIsStillABabaRoleAssignmentExtractor() throws IOException {
    try (Harness harness = new Harness()) {
      RemoteBabaRoleAssignmentExtractor extractor = extractor(harness, PATIENT);

      assertInstanceOf(BabaRoleAssignmentExtractor.class, extractor);
      assertInstanceOf(ClientBabaRoleAssignmentExtractor.class, extractor);
    }
  }

  @Test
  void aBurstOfCallsForOneUserIsOneRequest() throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(reply(200, JSON, ROLES));
      RemoteBabaRoleAssignmentExtractor extractor = extractor(harness, PATIENT);

      for (int i = 0; i < 5; i++) {
        assertEquals(
          List.of("viewer"),
          roleNames(extractor.getRoleAssignmentsForUser(token(SUBJECT)))
        );
      }

      assertEquals(1, harness.stub.seen.size());
    }
  }

  @Test
  void aServerErrorThenAnAnswerIsTwoRequestsAndTheAnswer() throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(reply(503, JSON, "")).then(reply(200, JSON, ROLES));
      RemoteBabaRoleAssignmentExtractor extractor = extractor(harness, PATIENT);

      assertEquals(
        List.of("viewer"),
        roleNames(extractor.getRoleAssignmentsForUser(token(SUBJECT)))
      );
      assertEquals(2, harness.stub.seen.size());
    }
  }

  @Test
  void twoServerErrorsAreAServerErrorAndTheFailureIsKeptForAWhile()
    throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(reply(500, JSON, "")).then(reply(503, JSON, ""));
      RemoteBabaRoleAssignmentExtractor extractor = extractor(harness, PATIENT);

      BabaException first = assertThrows(
        BabaException.class,
        () -> extractor.getRoleAssignmentsForUser(token(SUBJECT))
      );
      assertEquals(Kind.SERVER_ERROR, first.kind());
      assertEquals(2, harness.stub.seen.size());

      BabaException second = assertThrows(
        BabaException.class,
        () -> extractor.getRoleAssignmentsForUser(token(SUBJECT))
      );
      assertEquals(Kind.SERVER_ERROR, second.kind());
      assertEquals(
        2,
        harness.stub.seen.size(),
        "a call was sent within the failure time"
      );
    }
  }

  @Test
  void aStalledBabaIsATimeoutWithinTheBoundAndIsNotRepeated()
    throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(StubBaba.silent(10_000));
      RemoteBabaRoleAssignmentExtractor extractor = extractor(
        harness,
        IMPATIENT
      );

      long start = System.nanoTime();
      BabaException e = assertThrows(
        BabaException.class,
        () -> extractor.getRoleAssignmentsForUser(token(SUBJECT))
      );
      long took = java.time.Duration
        .ofNanos(System.nanoTime() - start)
        .toMillis();

      assertEquals(Kind.TIMEOUT, e.kind());
      assertTrue(took < 2_000, "took " + took + " ms");
      assertEquals(1, harness.stub.seen.size());
    }
  }

  @Test
  void aRefusedTokenIsReplacedAndTheRequestIsRepeated() throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(reply(401, JSON, "")).then(reply(200, JSON, ROLES));
      RemoteBabaRoleAssignmentExtractor extractor = extractor(harness, PATIENT);

      assertEquals(
        List.of("viewer"),
        roleNames(extractor.getRoleAssignmentsForUser(token(SUBJECT)))
      );
      assertEquals(
        List.of("Bearer web-tok-1", "Bearer web-tok-2"),
        harness.authorizations()
      );
    }
  }

  @Test
  void anUnknownFieldOfAnAssignmentKeepsTheAssignment() throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(
        reply(
          200,
          JSON,
          "[{\"r\":\"viewer\",\"o\":\"RB\",\"validUntil\":\"2027-01-01\"}]"
        )
      );
      RemoteBabaRoleAssignmentExtractor extractor = extractor(harness, PATIENT);

      List<RoleAssignment> roles = extractor.getRoleAssignmentsForUser(
        token(SUBJECT)
      );

      assertEquals(List.of("viewer"), roleNames(roles));
      assertEquals("RB", roles.get(0).o);
    }
  }

  @Test
  void noLogLineOfAnyLevelHasTheSubjectTheTokenOrTheAnswerAfterA4xx()
    throws IOException {
    try (Harness harness = new Harness(); Log log = new Log()) {
      harness.stub
        .then(
          reply(
            400,
            JSON,
            "{\"detail\":\"" + BODY_MARKER + " " + SUBJECT + "\"}"
          )
        )
        .then(
          reply(200, JSON, "[{\"r\":\"viewer\",\"o\":\"" + BODY_MARKER + "\"}]")
        );
      RemoteBabaRoleAssignmentExtractor extractor = extractor(harness, PATIENT);

      BabaException refused = assertThrows(
        BabaException.class,
        () -> extractor.getRoleAssignmentsForUser(token(SUBJECT))
      );
      assertEquals(Kind.CLIENT_ERROR, refused.kind());
      assertFalse(
        refused.getMessage().contains(BODY_MARKER),
        refused.getMessage()
      );

      assertEquals(
        List.of("viewer"),
        roleNames(extractor.getRoleAssignmentsForUser(token("subject-2")))
      );

      List<String> lines = log.lines();
      assertFalse(lines.isEmpty(), "no log line was captured");
      for (String line : lines) {
        assertFalse(line.contains("subject-"), line);
        assertFalse(line.contains(BODY_MARKER), line);
        assertFalse(line.contains("web-tok-"), line);
      }
    }
  }

  @Test
  void aRelativeUriResolvesAgainstTheBaseUrlOfTheWebClient()
    throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(reply(200, JSON, ROLES)).then(reply(200, JSON, ROLES));

      assertEquals(
        List.of("viewer"),
        roleNames(
          new RemoteBabaRoleAssignmentExtractor(
            harness.webClientWithBaseUrl(),
            "/users",
            PATIENT
          )
            .getRoleAssignmentsForUser(token(SUBJECT))
        )
      );
      assertEquals(
        List.of("viewer"),
        roleNames(
          new RemoteBabaRoleAssignmentExtractor(
            harness.webClientWithBaseUrl(),
            "",
            PATIENT
          )
            .getRoleAssignmentsForUser(token("subject-2"))
        )
      );

      assertEquals(
        List.of("/users/roleAssignments", "/roleAssignments"),
        harness.stub.seen.stream().map(StubBaba.Seen::path).toList()
      );
    }
  }
}
