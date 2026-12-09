package org.entur.ror.permission;

import static org.entur.ror.permission.RemoteBabaTestSupport.*;
import static org.entur.ror.permission.StubBaba.reply;
import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.entur.ror.permission.BabaException.Kind;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.rutebanken.helper.organisation.RoleAssignmentExtractor;
import org.slf4j.LoggerFactory;

/**
 * The composition of the role assignment extractor: the WebClient, the retry and the cache of {@link RemoteBabaClients}.
 * The behaviour of each of those parts is tested in its own class.
 */
class RemoteBabaRoleAssignmentExtractorTest {

  private static final Duration IMPATIENT = Duration.ofMillis(500);
  private static final String BODY_MARKER = "body-marker-4f1d";

  private static RemoteBabaRoleAssignmentExtractor extractor(
    Harness harness,
    Duration timeout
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
  void theDefaultBoundOfACallIsTwelveSeconds() {
    assertEquals(Duration.ofSeconds(12), RemoteBabaClients.DEFAULT_TIMEOUT);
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
      long took = Duration.ofNanos(System.nanoTime() - start).toMillis();

      assertEquals(Kind.TIMEOUT, e.kind());
      assertTrue(took < 2_000, "took " + took + " ms");
      assertEquals(1, harness.stub.seen.size());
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

  /** The loggers of the Baba packages, Spring and Reactor at TRACE, with the events kept as text. */
  private static final class Log implements AutoCloseable {

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(
      Logger.ROOT_LOGGER_NAME
    );
    private final Map<Logger, Level> levels = new LinkedHashMap<>();

    Log() {
      appender.start();
      for (String name : List.of(
        "org.entur.ror.permission",
        "org.springframework",
        "reactor"
      )) {
        Logger logger = (Logger) LoggerFactory.getLogger(name);
        levels.put(logger, logger.getLevel());
        logger.setLevel(Level.TRACE);
      }
      root.addAppender(appender);
    }

    List<String> lines() {
      return BabaClientContract
        .snapshot(appender)
        .stream()
        .map(BabaClientContract::text)
        .toList();
    }

    @Override
    public void close() {
      root.detachAppender(appender);
      levels.forEach(Logger::setLevel);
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
