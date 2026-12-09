package org.entur.ror.permission.restclient;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.entur.ror.permission.AuthenticatedUser;
import org.entur.ror.permission.BabaClient;
import org.entur.ror.permission.BabaException;
import org.entur.ror.permission.BabaException.Kind;
import org.entur.ror.permission.BabaJson;
import org.entur.ror.permission.BabaUser;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * A {@link BabaClient} on Spring's {@code RestClient}: {@code POST <base>/roleAssignments} and
 * {@code POST <base>/authenticatedUser} with the claims of the user, authorized with a token of this service.
 * <p>
 * One request for each call. The wait for the answer is bounded by {@code timeout}, the body included. The timeout is a
 * total deadline from the send, the connect included; {@link BabaTokenSupplier#token()} is not covered by it. A connect
 * that takes longer than the fixed 2 seconds is also a {@link Kind#TIMEOUT}. A 401 means Baba
 * refused the token: it is dropped with {@link BabaTokenSupplier#invalidate} and {@link Kind#UNAUTHORIZED} is thrown. Wrap
 * the client in a {@link org.entur.ror.permission.RetryingBabaClient} to repeat a call, and that in a
 * {@link org.entur.ror.permission.CachingBabaClient} to keep answers.
 * No message carries a token, the claims of the user or the body of an answer.
 */
public class RestClientBabaClient implements BabaClient {

  private static final int MAX_BODY_BYTES = 8 * 1024 * 1024;

  private record Answer(int status, String contentType, String body) {}

  private final String baseUrl;
  private final BabaTokenSupplier tokens;
  private final long timeoutNanos;
  private final RestClient restClient;

  public RestClientBabaClient(String baseUrl, BabaTokenSupplier tokens) {
    this(baseUrl, tokens, Duration.ofSeconds(3));
  }

  public RestClientBabaClient(
    String baseUrl,
    BabaTokenSupplier tokens,
    Duration timeout
  ) {
    if (timeout.isNegative() || timeout.isZero()) {
      throw new IllegalArgumentException("a wait of some time");
    }
    this.baseUrl = baseUrl.replaceAll("/+$", "");
    this.tokens = tokens;
    this.timeoutNanos =
      TimeUnit.MILLISECONDS.toNanos(Math.max(1, timeout.toMillis()));
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
    );
    factory.setReadTimeout(Duration.ofNanos(timeoutNanos));
    this.restClient = RestClient.builder().requestFactory(factory).build();
  }

  @Override
  public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
    return ask(
      "/roleAssignments",
      user,
      answer ->
        BabaJson.roleAssignments(
          answer.status(),
          answer.contentType(),
          answer.body()
        )
    );
  }

  @Override
  public BabaUser user(AuthenticatedUser user) {
    return ask(
      "/authenticatedUser",
      user,
      answer ->
        BabaJson.user(answer.status(), answer.contentType(), answer.body())
    );
  }

  private <T> T ask(
    String path,
    AuthenticatedUser user,
    Function<Answer, T> parse
  ) {
    String token;
    try {
      token = tokens.token();
    } catch (BabaException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new BabaException(
        Kind.UNAUTHORIZED,
        "no token for Baba: " + e.getClass().getSimpleName()
      );
    }
    if (token == null) {
      throw new BabaException(Kind.UNAUTHORIZED, "there is no token for Baba");
    }
    Answer answer = send(path, token, BabaJson.requestBody(user));
    int status = answer.status();
    if (status >= 200 && status < 300) {
      return parse.apply(answer);
    }
    if (status == 401) {
      try {
        tokens.invalidate(token);
      } catch (RuntimeException e) {
        throw new BabaException(
          Kind.UNAUTHORIZED,
          "Baba answered 401 and the token could not be dropped: " +
          e.getClass().getSimpleName(),
          401,
          null
        );
      }
      throw new BabaException(
        Kind.UNAUTHORIZED,
        "Baba answered 401",
        401,
        null
      );
    }
    if (status >= 500 && status < 600) {
      throw new BabaException(
        Kind.SERVER_ERROR,
        "Baba answered " + status,
        status,
        null
      );
    }
    if (status >= 400 && status < 500) {
      throw new BabaException(
        Kind.CLIENT_ERROR,
        "Baba answered " + status,
        status,
        null
      );
    }
    throw new BabaException(
      Kind.BAD_RESPONSE,
      "Baba answered " + status,
      status,
      null
    );
  }

  private Answer send(String path, String token, String body) {
    try {
      return exchange(path, token, body);
    } catch (RestClientException e) {
      throw unreachable(e);
    }
  }

  private Answer exchange(String path, String token, String body) {
    long started = System.nanoTime();
    return restClient
      .post()
      .uri(URI.create(baseUrl + path))
      .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
      .contentType(MediaType.APPLICATION_JSON)
      .accept(
        MediaType.APPLICATION_JSON,
        MediaType.parseMediaType("application/x-ndjson")
      )
      .body(body.getBytes(StandardCharsets.UTF_8))
      .exchange((request, response) -> {
        int status = response.getStatusCode().value();
        if (status < 200 || status >= 300) {
          response.getBody().close();
          return new Answer(status, "", "");
        }
        byte[] bytes;
        try {
          bytes = response.getBody().readNBytes(MAX_BODY_BYTES + 1);
        } catch (IOException e) {
          // Spring closes the body at the deadline and does not report an HttpTimeoutException, so a read that
          // fails at or after the deadline is the timeout
          if (System.nanoTime() - started >= timeoutNanos) {
            throw new BabaException(
              Kind.TIMEOUT,
              "Baba did not answer in time",
              e
            );
          }
          throw e;
        }
        if (bytes.length > MAX_BODY_BYTES) {
          response.getBody().close();
          throw new BabaException(
            Kind.BAD_RESPONSE,
            "Baba's answer is too long"
          );
        }
        MediaType type = response.getHeaders().getContentType();
        return new Answer(
          status,
          type == null ? "" : type.toString(),
          new String(bytes, StandardCharsets.UTF_8)
        );
      });
  }

  /** Any failure of the exchange other than a body timeout: a timeout may be the cause of the cause. */
  private static BabaException unreachable(RestClientException e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (
        t instanceof HttpTimeoutException || t instanceof SocketTimeoutException
      ) {
        return new BabaException(
          Kind.TIMEOUT,
          "Baba did not answer in time",
          e
        );
      }
    }
    Throwable cause = e.getCause();
    return new BabaException(
      Kind.UNREACHABLE,
      "Baba could not be reached: " +
      (cause == null ? e.getClass() : cause.getClass()).getSimpleName(),
      e
    );
  }
}
