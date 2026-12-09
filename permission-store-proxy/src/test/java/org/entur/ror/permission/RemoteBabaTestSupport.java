package org.entur.ror.permission;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.WebClient;

/** What the {@code Remote*} extractor tests share: a token, a stub Baba behind a WebClient, and the log lines. */
final class RemoteBabaTestSupport {

  static final String JSON = "application/json";
  static final String SUBJECT = "subject-1";
  static final String ROLES = "[{\"r\":\"viewer\",\"o\":\"RB\"}]";
  static final String BODY_MARKER = "body-marker-4f1d";
  /** A bound that a call with a stub answer does not reach. */
  static final Duration PATIENT = Duration.ofSeconds(2);
  /** A bound that a stalled call reaches at once. */
  static final Duration IMPATIENT = Duration.ofMillis(500);

  private RemoteBabaTestSupport() {}

  static JwtAuthenticationToken token(String subject) {
    Jwt jwt = Jwt
      .withTokenValue("jwt-of-" + subject)
      .header("alg", "none")
      .claims(claims ->
        claims.putAll(Map.of("sub", subject, "iss", "https://example.org/"))
      )
      .build();
    return new JwtAuthenticationToken(jwt);
  }

  static List<String> roleNames(List<RoleAssignment> roles) {
    return roles.stream().map(role -> role.r).toList();
  }

  /**
   * A stub Baba and a WebClient on the JDK connector. The WebClient's filter stands in for the OAuth2 filter of the
   * application: it sends the token of the service, and a new one after each 401 that Baba has answered.
   */
  static final class Harness implements AutoCloseable {

    final StubBaba stub;
    private final AtomicInteger refusals = new AtomicInteger();

    Harness() throws IOException {
      stub = new StubBaba();
    }

    WebClient webClient() {
      return WebClient
        .builder()
        .clientConnector(new JdkClientHttpConnector())
        .filter(tokenFilter())
        .build();
    }

    /** As {@link #webClient()}, with the stub Baba as the base URL, so that a relative uri resolves against it. */
    WebClient webClientWithBaseUrl() {
      return WebClient
        .builder()
        .baseUrl(stub.baseUrl())
        .clientConnector(new JdkClientHttpConnector())
        .filter(tokenFilter())
        .build();
    }

    List<String> authorizations() {
      return stub.seen.stream().map(StubBaba.Seen::authorization).toList();
    }

    private ExchangeFilterFunction tokenFilter() {
      return (request, next) ->
        next
          .exchange(
            ClientRequest
              .from(request)
              .headers(headers ->
                headers.set(
                  HttpHeaders.AUTHORIZATION,
                  "Bearer web-tok-" + (refusals.get() + 1)
                )
              )
              .build()
          )
          .doOnNext(response -> {
            if (response.statusCode().value() == 401) {
              refusals.incrementAndGet();
            }
          });
    }

    @Override
    public void close() {
      stub.close();
    }
  }

  /**
   * Every log event of the Baba packages, Spring and Reactor, at TRACE, as text: the message and the messages of its
   * exception chain. The levels are restored by {@link #close()}.
   */
  static final class Log implements AutoCloseable {

    private static final List<String> LOGGERS = List.of(
      "org.entur.ror.permission",
      "org.springframework",
      "reactor"
    );

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(
      Logger.ROOT_LOGGER_NAME
    );
    private final Map<Logger, Level> levels = new LinkedHashMap<>();

    Log() {
      appender.start();
      for (String name : LOGGERS) {
        Logger logger = (Logger) LoggerFactory.getLogger(name);
        levels.put(logger, logger.getLevel());
        logger.setLevel(Level.TRACE);
      }
      root.addAppender(appender);
    }

    /** The lines so far. A connector's thread may still log, so the copy is taken under the appender's lock. */
    List<String> lines() {
      List<ILoggingEvent> events;
      synchronized (appender) {
        events = new ArrayList<>(appender.list);
      }
      return events.stream().map(Log::text).toList();
    }

    private static String text(ILoggingEvent event) {
      StringBuilder text = new StringBuilder(event.getFormattedMessage());
      for (
        IThrowableProxy t = event.getThrowableProxy();
        t != null;
        t = t.getCause()
      ) {
        text
          .append(' ')
          .append(t.getClassName())
          .append(' ')
          .append(t.getMessage());
      }
      return text.toString();
    }

    @Override
    public void close() {
      root.detachAppender(appender);
      levels.forEach(Logger::setLevel);
    }
  }
}
