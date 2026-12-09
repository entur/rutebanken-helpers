package org.entur.ror.permission;

import static org.entur.ror.permission.RemoteBabaTestSupport.*;
import static org.entur.ror.permission.StubBaba.reply;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.entur.ror.permission.BabaException.Kind;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.user.UserInfoExtractor;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * The user info extractor over the composition of {@link RemoteBabaClients}, which the role assignment extractor tests
 * cover for the retry, the cache and the bounds.
 */
class RemoteBabaUserInfoExtractorTest {

  private static final String KARI =
    "[{\"username\":\"kari\",\"isClient\":false,\"contactDetails\":{\"firstName\":\"Kari\",\"lastName\":\"Nordmann\"}}]";

  private static RemoteBabaUserInfoExtractor extractor(
    Harness harness,
    Duration timeout
  ) {
    return new RemoteBabaUserInfoExtractor(
      harness.webClient(),
      harness.stub.baseUrl(),
      timeout
    );
  }

  /** Runs the call with the authentication as the current one of this thread, and clears it afterwards. */
  private static <T> T asCurrent(
    Authentication authentication,
    Supplier<T> call
  ) {
    SecurityContextHolder.getContext().setAuthentication(authentication);
    try {
      return call.get();
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  @Test
  void thePublicConstructorIsAUserInfoExtractorOverTheClient()
    throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(reply(200, JSON, KARI));
      UserInfoExtractor extractor = new RemoteBabaUserInfoExtractor(
        harness.webClient(),
        harness.stub.baseUrl()
      );

      assertEquals(
        "Kari Nordmann",
        asCurrent(token(SUBJECT), extractor::getPreferredName)
      );
    }
  }

  @Test
  void theTypeIsStillAUserInfoExtractorOverTheClient() throws IOException {
    try (Harness harness = new Harness()) {
      RemoteBabaUserInfoExtractor extractor = extractor(harness, PATIENT);

      assertInstanceOf(UserInfoExtractor.class, extractor);
      assertInstanceOf(ClientBabaUserInfoExtractor.class, extractor);
    }
  }

  @Test
  void theNamesOfTheJwtOfTheCallerAreReadAndABurstIsOneRequest()
    throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(reply(200, JSON, KARI));
      RemoteBabaUserInfoExtractor extractor = extractor(harness, PATIENT);

      String name = asCurrent(token(SUBJECT), extractor::getPreferredName);
      String username = asCurrent(
        token(SUBJECT),
        extractor::getPreferredUsername
      );

      assertEquals("Kari Nordmann", name);
      assertEquals("kari", username);
      assertEquals(1, harness.stub.seen.size());
      assertEquals("/authenticatedUser", harness.stub.seen.get(0).path());
      assertTrue(
        harness.stub.seen.get(0).body().contains("\"subject\":\"subject-1\"")
      );
    }
  }

  @Test
  void theJwtIsNotReadOnAnotherThread() throws Exception {
    try (Harness harness = new Harness()) {
      RemoteBabaUserInfoExtractor extractor = extractor(harness, PATIENT);
      AtomicReference<String> seenElsewhere = new AtomicReference<>("unset");

      asCurrent(
        token(SUBJECT),
        () -> {
          Thread other = new Thread(() ->
            seenElsewhere.set(extractor.getPreferredUsername())
          );
          other.start();
          try {
            other.join(5_000);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          return null;
        }
      );

      assertNull(seenElsewhere.get());
      assertTrue(harness.stub.seen.isEmpty());
    }
  }

  @Test
  void aNonJwtAuthenticationGivesNullAndNoRequest() throws IOException {
    try (Harness harness = new Harness()) {
      RemoteBabaUserInfoExtractor extractor = extractor(harness, PATIENT);
      Authentication plain = new TestingAuthenticationToken("u", "p");

      assertNull(asCurrent(plain, extractor::getPreferredName));
      assertNull(asCurrent(plain, extractor::getPreferredUsername));
      assertTrue(harness.stub.seen.isEmpty());
    }
  }

  @Test
  void anApiClientIsNamedWithTheSuffix() throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(
        reply(200, JSON, "[{\"username\":\"svc\",\"isClient\":true}]")
      );
      RemoteBabaUserInfoExtractor extractor = extractor(harness, PATIENT);
      Authentication client = token("svc@clients");

      assertEquals(
        "svc (API Client)",
        asCurrent(client, extractor::getPreferredName)
      );
      assertEquals(
        "svc (API Client)",
        asCurrent(client, extractor::getPreferredUsername)
      );
    }
  }

  @Test
  void aUserWithoutContactDetailsIsNamedByTheUsername() throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(
        reply(200, JSON, "[{\"username\":\"kari\",\"isClient\":false}]")
      );
      RemoteBabaUserInfoExtractor extractor = extractor(harness, PATIENT);

      assertEquals(
        "kari",
        asCurrent(token(SUBJECT), extractor::getPreferredName)
      );
    }
  }

  @Test
  void noUserIsABadResponse() throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(reply(200, JSON, "[]"));
      RemoteBabaUserInfoExtractor extractor = extractor(harness, PATIENT);

      BabaException e = assertThrows(
        BabaException.class,
        () -> asCurrent(token(SUBJECT), extractor::getPreferredName)
      );
      assertEquals(Kind.BAD_RESPONSE, e.kind());
    }
  }

  @Test
  void twoUsersAreABadResponse() throws IOException {
    try (Harness harness = new Harness()) {
      harness.stub.then(
        reply(
          200,
          JSON,
          "[{\"username\":\"kari\",\"isClient\":false},{\"username\":\"ola\",\"isClient\":false}]"
        )
      );
      RemoteBabaUserInfoExtractor extractor = extractor(harness, PATIENT);

      BabaException e = assertThrows(
        BabaException.class,
        () -> asCurrent(token(SUBJECT), extractor::getPreferredUsername)
      );
      assertEquals(Kind.BAD_RESPONSE, e.kind());
    }
  }
}
