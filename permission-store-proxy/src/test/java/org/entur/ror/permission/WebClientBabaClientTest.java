package org.entur.ror.permission;

import static org.entur.ror.permission.StubBaba.reply;
import static org.junit.jupiter.api.Assertions.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.entur.ror.permission.BabaException.Kind;
import org.junit.jupiter.api.Test;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.reactive.ClientHttpConnector;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

/**
 * The behaviour of {@link WebClientBabaClient} that the contract does not hold: its codec limit, its request, the logging
 * of Spring, its base URL and its construction.
 * <p>
 * The WebClient has the JDK connector, so the tests need no Netty. The exchange filter stands in for the OAuth2 filter of
 * the application: it sends the token of the service, and gives a new one after Baba has refused the current one.
 */
class WebClientBabaClientTest extends BabaClientContract {

  private static final int CODEC_LIMIT = 8 * 1024 * 1024;

  /** The token of the filter: a new one after each 401 that the filter has seen. */
  private static ExchangeFilterFunction tokenFilter(AtomicInteger refusals) {
    return (request, next) ->
      next
        .exchange(
          ClientRequest
            .from(request)
            .headers(h ->
              h.set("Authorization", "Bearer web-tok-" + (refusals.get() + 1))
            )
            .build()
        )
        .doOnNext(response -> {
          if (response.statusCode().value() == 401) {
            refusals.incrementAndGet();
          }
        });
  }

  /** The connector of the WebClient under test: Spring's JDK connector here, Reactor Netty in the subclass. */
  protected ClientHttpConnector connector() {
    return new JdkClientHttpConnector();
  }

  private WebClient webClient(
    int codecLimit,
    ExchangeFilterFunction... filters
  ) {
    ExchangeStrategies strategies = ExchangeStrategies
      .builder()
      .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(codecLimit))
      .build();
    WebClient.Builder builder = WebClient
      .builder()
      .clientConnector(connector())
      .exchangeStrategies(strategies);
    for (ExchangeFilterFunction filter : filters) {
      builder.filter(filter);
    }
    return builder.build();
  }

  @Override
  protected BabaClient client(String baseUrl, Duration timeout) {
    AtomicInteger refusals = new AtomicInteger();
    return new WebClientBabaClient(
      webClient(CODEC_LIMIT, tokenFilter(refusals)),
      baseUrl,
      timeout
    );
  }

  @Override
  protected String authorizationAfter(int refusals) {
    return "Bearer web-tok-" + (refusals + 1);
  }

  @Test
  void unknownFieldsAreIgnoredAndTheAssignmentIsKept() {
    baba.then(
      reply(
        200,
        "application/json",
        "[{\"r\":\"viewer\",\"o\":\"RB\",\"validUntil\":\"2027-01-01\"},{\"r\":\"editor\",\"o\":\"RB\"}]"
      )
    );

    List<RoleAssignment> roles = client().roleAssignments(USER);

    assertEquals(
      List.of("viewer", "editor"),
      roles.stream().map(r -> r.r).toList()
    );
  }

  @Test
  void aFilterThatDelaysBeyondTheTimeoutIsATimeoutAndNothingIsSent()
    throws Exception {
    BabaClient client = new WebClientBabaClient(
      webClient(
        CODEC_LIMIT,
        (request, next) ->
          Mono.delay(Duration.ofSeconds(10)).then(next.exchange(request))
      ),
      baba.baseUrl(),
      Duration.ofMillis(500)
    );

    BabaException e = failureWithin(1_500, client);

    assertEquals(Kind.TIMEOUT, e.kind());
    Thread.sleep(500);
    assertTrue(baba.seen.isEmpty(), "a request was sent after the timeout");
  }

  @Test
  void theBodyOfTheRequestIsNotLoggedAtDebug() {
    Logger spring = (Logger) LoggerFactory.getLogger("org.springframework");
    Level before = spring.getLevel();
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    spring.setLevel(Level.DEBUG);
    spring.addAppender(appender);
    try {
      baba.then(reply(200, "application/json", ROLES));

      assertEquals(1, client().roleAssignments(USER).size());
      assertEquals(1, baba.seen.size());
      assertTrue(
        baba.seen.get(0).body().contains("subject-1"),
        "the request carries the subject"
      );

      List<ILoggingEvent> debug = snapshot(appender)
        .stream()
        .filter(event -> event.getLevel() == Level.DEBUG)
        .toList();
      assertFalse(debug.isEmpty(), "no DEBUG line of Spring was captured");
      for (ILoggingEvent event : snapshot(appender)) {
        String line = text(event);
        assertFalse(line.contains("subject-1"), line);
        assertFalse(line.contains("body-marker"), line);
      }
    } finally {
      spring.detachAppender(appender);
      spring.setLevel(before);
    }
  }

  @Test
  void aBodyOverTheCodecLimitIsABadResponseAndAnErrorOverItIsItsStatus() {
    WebClient small = webClient(1024);
    BabaClient client = new WebClientBabaClient(
      small,
      baba.baseUrl(),
      Duration.ofSeconds(3)
    );

    baba.then(StubBaba.chunked(200, 2048)).then(StubBaba.chunked(503, 2048));

    assertEquals(Kind.BAD_RESPONSE, failureWithin(1_500, client).kind());
    BabaException serverError = failureWithin(1_500, client);
    assertEquals(Kind.SERVER_ERROR, serverError.kind());
    assertEquals(503, serverError.status().orElseThrow());
  }

  @Test
  void aValidAnswerOverTheCodecLimitIsTooLongEvenThoughItIsValid() {
    WebClient small = webClient(1024);
    baba.then(reply(200, "application/json", ROLES + " ".repeat(2048)));

    BabaException e = failureWithin(
      1_500,
      new WebClientBabaClient(small, baba.baseUrl(), Duration.ofSeconds(3))
    );

    assertEquals(Kind.BAD_RESPONSE, e.kind());
    assertTrue(e.getMessage().contains("too long"), e.getMessage());
    assertNull(e.getCause());
  }

  @Test
  void theCodecLimitOfTheWebClientIsTheOneThatApplies() {
    baba.then(reply(200, "application/json", ROLES + " ".repeat(300 * 1024)));

    assertEquals(1, client().roleAssignments(USER).size());
  }

  protected BabaClient clientFailingWith(Throwable failure) {
    return new WebClientBabaClient(
      webClient(CODEC_LIMIT, (request, next) -> Mono.error(failure)),
      baba.baseUrl(),
      Duration.ofSeconds(3)
    );
  }

  @Test
  void aBabaExceptionOfThePipelineIsPassedOn() {
    BabaException thrown = new BabaException(
      Kind.CLIENT_ERROR,
      "thrown",
      418,
      null
    );

    assertSame(thrown, failure(clientFailingWith(thrown)));
  }

  @Test
  void aWebClientResponseExceptionIsItsStatus() {
    BabaException e = failure(
      clientFailingWith(
        WebClientResponseException.create(
          503,
          "Service Unavailable",
          HttpHeaders.EMPTY,
          new byte[0],
          null
        )
      )
    );

    assertEquals(Kind.SERVER_ERROR, e.kind());
    assertEquals(503, e.status().orElseThrow());
  }

  @Test
  void aConnectTimeoutIsUnreachableAndAnotherTimeoutIsATimeout() {
    BabaException connect = failure(
      clientFailingWith(
        new WebClientRequestException(
          new HttpConnectTimeoutException("connect timed out"),
          HttpMethod.POST,
          URI.create(baba.baseUrl()),
          HttpHeaders.EMPTY
        )
      )
    );
    BabaException other = failure(
      clientFailingWith(
        new WebClientRequestException(
          new HttpTimeoutException("request timed out"),
          HttpMethod.POST,
          URI.create(baba.baseUrl()),
          HttpHeaders.EMPTY
        )
      )
    );

    assertEquals(Kind.UNREACHABLE, connect.kind());
    assertEquals(Kind.TIMEOUT, other.kind());
  }

  @Test
  void anUnexpectedFailureDoesNotCopyItsMessageOrKeepItsCause() {
    BabaException e = failure(
      clientFailingWith(new IllegalStateException("secret-x"))
    );

    assertEquals(Kind.UNREACHABLE, e.kind());
    assertFalse(e.getMessage().contains("secret-x"), e.getMessage());
    assertNull(e.getCause());
  }

  @Test
  void aUserIsReadFromTheAnswerOfAuthenticatedUser() {
    baba.then(
      reply(
        200,
        "application/json",
        "[{\"username\":\"kari\",\"isClient\":false,\"contactDetails\":{\"firstName\":\"Kari\"}}]"
      )
    );

    BabaUser user = client().user(USER);

    assertEquals("kari", user.username);
    assertEquals("Kari", user.contactDetails.firstName);
    assertEquals("/authenticatedUser", baba.seen.get(0).path());
  }

  @Test
  void theConstructionIsChecked() {
    WebClient webClient = webClient(CODEC_LIMIT);
    assertThrows(
      NullPointerException.class,
      () -> new WebClientBabaClient(null, "http://example.org")
    );
    assertThrows(
      NullPointerException.class,
      () -> new WebClientBabaClient(webClient, null)
    );
    assertThrows(
      NullPointerException.class,
      () -> new WebClientBabaClient(webClient, "http://example.org", null)
    );
    assertThrows(
      IllegalArgumentException.class,
      () ->
        new WebClientBabaClient(webClient, "http://example.org", Duration.ZERO)
    );
    assertThrows(
      IllegalArgumentException.class,
      () ->
        new WebClientBabaClient(
          webClient,
          "http://example.org",
          Duration.ofSeconds(-1)
        )
    );
    for (String url : List.of(
      "baba.example.org/services/organisations/users",
      "http://bad host/users",
      "/users",
      "ftp://example.org/",
      "",
      "http://example.org///"
    )) {
      assertDoesNotThrow(() -> new WebClientBabaClient(webClient, url), url);
    }
  }

  /**
   * A relative uri is resolved against the base URL of the WebClient: the path of the request is the uri with the path of
   * the call appended.
   */
  @Test
  void aRelativeUriResolvesAgainstTheBaseUrlOfTheWebClient() {
    WebClient relative = WebClient
      .builder()
      .baseUrl(baba.baseUrl())
      .clientConnector(connector())
      .build();
    baba
      .then(reply(200, "application/json", ROLES))
      .then(reply(200, "application/json", ROLES))
      .then(reply(200, "application/json", "[{\"username\":\"kari\"}]"))
      .then(reply(200, "application/json", ROLES))
      .then(reply(200, "application/json", ROLES));

    new WebClientBabaClient(relative, "/users", Duration.ofSeconds(3))
      .roleAssignments(USER);
    new WebClientBabaClient(relative, "/users/", Duration.ofSeconds(3))
      .roleAssignments(USER);
    new WebClientBabaClient(relative, "", Duration.ofSeconds(3)).user(USER);
    new WebClientBabaClient(relative, "users", Duration.ofSeconds(3))
      .roleAssignments(USER);
    new WebClientBabaClient(relative, "/", Duration.ofSeconds(3))
      .roleAssignments(USER);

    assertEquals(
      List.of(
        "/users/roleAssignments",
        "/users/roleAssignments",
        "/authenticatedUser",
        "/users/roleAssignments",
        "/roleAssignments"
      ),
      baba.seen.stream().map(StubBaba.Seen::path).toList()
    );
  }
}
