package org.entur.ror.permission.restclient;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.entur.ror.permission.AuthenticatedUser;
import org.entur.ror.permission.BabaClient;
import org.entur.ror.permission.BabaException;
import org.entur.ror.permission.BabaException.Kind;
import org.entur.ror.permission.BabaUser;
import org.entur.ror.permission.BabaWireFormat;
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
 * One request for each call. A call waits at most {@code timeout} for everything: the token from
 * {@link BabaTokenSupplier#token()}, the connect, the headers and the body. A call that takes longer is a
 * {@link Kind#TIMEOUT}, and the caller is released at once. A 401 means Baba refused the token: it is dropped with
 * {@link BabaTokenSupplier#invalidate} and {@link Kind#UNAUTHORIZED} is thrown. Wrap the client in a
 * {@link org.entur.ror.permission.RetryingBabaClient} to repeat a call, and that in a
 * {@link org.entur.ror.permission.CachingBabaClient} to keep answers.
 * <p>
 * The call runs on a worker thread of this class, and the caller waits for it: an interrupt of the caller ends the wait
 * with its flag set again, on every Java version (the body stream of Java 17 swallows an interrupt of the thread that
 * reads). The token supplier is therefore called on that worker, not on the caller's thread, so it must not depend on
 * the caller's thread (a security context, say). A worker that is released is interrupted and ends at the latest when the
 * read timeout, which is a second longer than {@code timeout}, closes the body; one that is stuck in
 * {@code token()} is held until that returns.
 * No message carries a token, the claims of the user or the body of an answer.
 */
public class RestClientBabaClient implements BabaClient {

  private static final int MAX_BODY_BYTES = 8 * 1024 * 1024;
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
  private static final Duration BACKSTOP = Duration.ofSeconds(1);

  private static final ExecutorService CALLS =
    Executors.newCachedThreadPool(runnable -> {
      Thread thread = new Thread(runnable, "baba-call");
      thread.setDaemon(true);
      return thread;
    });

  private record Answer(int status, String body) {}

  private final String baseUrl;
  private final BabaTokenSupplier tokens;
  private final Duration timeout;
  private final RestClient restClient;

  public RestClientBabaClient(String baseUrl, BabaTokenSupplier tokens) {
    this(baseUrl, tokens, Duration.ofSeconds(12));
  }

  public RestClientBabaClient(
    String baseUrl,
    BabaTokenSupplier tokens,
    Duration timeout
  ) {
    Objects.requireNonNull(baseUrl, "baseUrl");
    Objects.requireNonNull(tokens, "tokens");
    Objects.requireNonNull(timeout, "timeout");
    if (timeout.isNegative() || timeout.isZero()) {
      throw new IllegalArgumentException("a wait of some time");
    }
    this.baseUrl = withoutTrailingSlashes(baseUrl);
    requireHttpUrl(this.baseUrl);
    this.tokens = tokens;
    this.timeout = timeout;
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
      HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()
    );
    // not the bound of a call, which is the wait of the caller: this ends the worker that the caller has given up
    factory.setReadTimeout(timeout.plus(BACKSTOP));
    this.restClient = RestClient.builder().requestFactory(factory).build();
  }

  private static String withoutTrailingSlashes(String url) {
    int end = url.length();
    while (end > 0 && url.charAt(end - 1) == '/') {
      end--;
    }
    return url.substring(0, end);
  }

  private static void requireHttpUrl(String url) {
    URI uri;
    try {
      uri = URI.create(url);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("the base URL is not a URL", e);
    }
    String scheme = uri.getScheme();
    if (
      uri.getHost() == null ||
      !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
    ) {
      throw new IllegalArgumentException(
        "the base URL is an http or https URL with a host"
      );
    }
  }

  @Override
  public List<RoleAssignment> roleAssignments(AuthenticatedUser user) {
    return ask(
      "/roleAssignments",
      user,
      answer -> BabaWireFormat.roleAssignments(answer.status(), answer.body())
    );
  }

  @Override
  public BabaUser user(AuthenticatedUser user) {
    return ask(
      "/authenticatedUser",
      user,
      answer -> BabaWireFormat.user(answer.body())
    );
  }

  private <T> T ask(
    String path,
    AuthenticatedUser user,
    Function<Answer, T> parse
  ) {
    AtomicBoolean givenUp = new AtomicBoolean();
    Future<T> call = CALLS.submit(() -> call(path, user, parse, givenUp));
    try {
      return call.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      givenUp.set(true);
      call.cancel(true);
      throw new BabaException(Kind.TIMEOUT, "Baba did not answer in time");
    } catch (InterruptedException e) {
      givenUp.set(true);
      call.cancel(true);
      Thread.currentThread().interrupt();
      throw new BabaException(
        Kind.UNREACHABLE,
        "interrupted while waiting for Baba",
        e
      );
    } catch (ExecutionException e) {
      if (e.getCause() instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (e.getCause() instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("the call to Baba failed", e.getCause());
    }
  }

  private <T> T call(
    String path,
    AuthenticatedUser user,
    Function<Answer, T> parse,
    AtomicBoolean givenUp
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
    if (givenUp.get() || Thread.currentThread().isInterrupted()) {
      // the caller has been told, and a supplier may have swallowed the interrupt: send nothing
      throw new BabaException(Kind.UNREACHABLE, "the caller has given up");
    }
    Answer answer = send(path, token, BabaWireFormat.requestBody(user));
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
    return restClient
      .post()
      .uri(URI.create(baseUrl + path))
      .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
      .contentType(MediaType.APPLICATION_JSON)
      .accept(MediaType.APPLICATION_JSON)
      .body(body.getBytes(StandardCharsets.UTF_8))
      .exchange((request, response) -> {
        int status = response.getStatusCode().value();
        if (status < 200 || status >= 300) {
          response.getBody().close();
          return new Answer(status, "");
        }
        byte[] bytes = response.getBody().readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) {
          response.getBody().close();
          throw new BabaException(
            Kind.BAD_RESPONSE,
            "Baba's answer is too long"
          );
        }
        return new Answer(status, new String(bytes, StandardCharsets.UTF_8));
      });
  }

  /**
   * Any failure of the exchange. A connect that is too slow is {@link Kind#UNREACHABLE}, so that it is tried again; a
   * timeout of the request may be the cause of the cause.
   */
  static BabaException unreachable(RestClientException e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof HttpConnectTimeoutException) {
        return new BabaException(
          Kind.UNREACHABLE,
          "Baba could not be reached in time",
          e
        );
      }
    }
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
