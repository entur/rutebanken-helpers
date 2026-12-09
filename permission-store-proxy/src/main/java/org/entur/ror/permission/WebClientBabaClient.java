package org.entur.ror.permission;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.entur.ror.permission.BabaException.Kind;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.springframework.core.ResolvableType;
import org.springframework.core.codec.AbstractDataBufferDecoder;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.codec.DecoderHttpMessageReader;
import org.springframework.http.codec.HttpMessageReader;
import org.springframework.web.reactive.function.BodyExtractors;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;

/**
 * A {@link BabaClient} on Spring's {@code WebClient}: {@code POST <uri>/roleAssignments} and
 * {@code POST <uri>/authenticatedUser} with the claims of the user. The WebClient supplies the connector and the
 * authorization: an OAuth2 exchange filter adds the token of this service, and drops it when Baba answers 401, so that a
 * repeated call gets a new one.
 * <p>
 * One request for each call. The whole call, the token from the filter, the connect, the headers and the body, waits at
 * most {@code timeout}; a call that takes longer is a {@link Kind#TIMEOUT}. Wrap this client in a
 * {@link RetryingBabaClient} to repeat a call, and that in a {@link CachingBabaClient} to keep answers.
 * <p>
 * The status of an answer decides the kind before the body is read: a body of an error is released, not read. A body of
 * an answer is read as bytes under the limit of the codecs of the WebClient, so a larger answer is a
 * {@link Kind#BAD_RESPONSE}. The caller of the WebClient should keep the codecs' limit at least as large as the answers
 * of Baba.
 * <p>
 * Role assignments are read leniently: a field that the reader does not know is ignored and the assignment is kept, as the
 * {@code Remote*} extractors of this module read them (Spring's Jackson decoder does not fail on unknown properties). A
 * field that Baba adds to an assignment is therefore not a reason to refuse the answer. The core reader drops such an
 * assignment unless it is told to ignore the field.
 * <p>
 * No message carries a token, the claims of the user or the body of an answer.
 */
public class WebClientBabaClient implements BabaClient {

  private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(12);
  private static final int MAX_CAUSE_DEPTH = 20;
  private static final int DEFAULT_MAX_IN_MEMORY_SIZE = 256 * 1024;

  private final WebClient webClient;
  private final String baseUrl;
  private final Duration timeout;

  public WebClientBabaClient(WebClient webClient, String uri) {
    this(webClient, uri, DEFAULT_TIMEOUT);
  }

  public WebClientBabaClient(
    WebClient webClient,
    String uri,
    Duration timeout
  ) {
    Objects.requireNonNull(webClient, "webClient");
    Objects.requireNonNull(uri, "uri");
    Objects.requireNonNull(timeout, "timeout");
    if (timeout.isNegative() || timeout.isZero()) {
      throw new IllegalArgumentException("a wait of some time");
    }
    this.webClient = webClient;
    this.baseUrl = withoutTrailingSlashes(uri);
    requireHttpUrl(this.baseUrl);
    this.timeout = timeout;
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
      answer ->
        BabaWireFormat.roleAssignments(
          answer.status(),
          answer.body(),
          BabaWireFormat.UnknownFields.IGNORE
        )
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

  private record Answer(int status, String body) {}

  private <T> T ask(
    String path,
    AuthenticatedUser user,
    Function<Answer, T> parse
  ) {
    byte[] body = BabaWireFormat
      .requestBody(user)
      .getBytes(StandardCharsets.UTF_8);
    Mono<T> call = webClient
      .post()
      .uri(URI.create(baseUrl + path))
      .contentType(MediaType.APPLICATION_JSON)
      .accept(MediaType.APPLICATION_JSON)
      .bodyValue(body)
      .exchangeToMono(WebClientBabaClient::answer)
      .map(parse);
    try {
      T result = call.timeout(timeout).block();
      if (result == null) {
        throw new BabaException(Kind.BAD_RESPONSE, "Baba gave no answer");
      }
      return result;
    } catch (RuntimeException e) {
      throw failure(e);
    }
  }

  /**
   * The status decides the kind before the body is read. An error body is cancelled, not drained: the WebClient's
   * {@code exchangeToMono} drains an unread body before it propagates an error, and a stalled error body would then
   * hold the error until the timeout. The body of an answer is read as bytes, so that Spring never parses the
   * Content-Type header and never logs the text of the body.
   */
  private static Mono<Answer> answer(ClientResponse response) {
    HttpStatusCode code = response.statusCode();
    int status = code.value();
    if (!code.is2xxSuccessful()) {
      Disposable cancelled = response
        .body(BodyExtractors.toDataBuffers())
        .subscribe(DataBufferUtils::release);
      cancelled.dispose();
      return Mono.error(statusFailure(status));
    }
    return DataBufferUtils
      .join(response.body(BodyExtractors.toDataBuffers()), codecLimit(response))
      .map(buffer -> {
        try {
          byte[] bytes = new byte[buffer.readableByteCount()];
          buffer.read(bytes);
          return new Answer(status, new String(bytes, StandardCharsets.UTF_8));
        } finally {
          DataBufferUtils.release(buffer);
        }
      })
      .defaultIfEmpty(new Answer(status, ""));
  }

  /**
   * The limit that the codecs of the WebClient put on a body held in memory: the one of the decoder of bytes, which is the
   * decoder that the WebClient uses for a body it reads whole. Spring's default if there is none.
   */
  private static int codecLimit(ClientResponse response) {
    for (HttpMessageReader<?> reader : response.strategies().messageReaders()) {
      if (
        reader instanceof DecoderHttpMessageReader<?> decoding &&
        decoding.getDecoder() instanceof AbstractDataBufferDecoder<?> decoder &&
        decoder.canDecode(
          ResolvableType.forClass(byte[].class),
          MediaType.APPLICATION_OCTET_STREAM
        )
      ) {
        return decoder.getMaxInMemorySize();
      }
    }
    return DEFAULT_MAX_IN_MEMORY_SIZE;
  }

  private static BabaException statusFailure(int status) {
    if (status == 401) {
      return new BabaException(
        Kind.UNAUTHORIZED,
        "Baba answered 401",
        401,
        null
      );
    }
    if (status >= 500 && status < 600) {
      return new BabaException(
        Kind.SERVER_ERROR,
        "Baba answered " + status,
        status,
        null
      );
    }
    if (status >= 400 && status < 500) {
      return new BabaException(
        Kind.CLIENT_ERROR,
        "Baba answered " + status,
        status,
        null
      );
    }
    return new BabaException(
      Kind.BAD_RESPONSE,
      "Baba answered " + status,
      status,
      null
    );
  }

  /**
   * Maps what the call threw. A {@link BabaException} passes unchanged. An interrupt of the caller is
   * {@link Kind#UNREACHABLE} and leaves the flag set. Anything else is classified by its cause chain, and a message of
   * the original is never copied.
   */
  private static BabaException failure(RuntimeException e) {
    BabaException babaFailure = find(e, BabaException.class);
    if (babaFailure != null) {
      return babaFailure;
    }
    InterruptedException interrupt = find(e, InterruptedException.class);
    if (interrupt != null) {
      if (!Thread.currentThread().isInterrupted()) {
        Thread.currentThread().interrupt();
      }
      return new BabaException(
        Kind.UNREACHABLE,
        "interrupted while waiting for Baba",
        interrupt
      );
    }
    WebClientResponseException response = find(
      e,
      WebClientResponseException.class
    );
    if (response != null) {
      return statusFailure(response.getStatusCode().value());
    }
    if (find(e, DataBufferLimitException.class) != null) {
      return new BabaException(Kind.BAD_RESPONSE, "Baba's answer is too long");
    }
    WebClientRequestException request = find(
      e,
      WebClientRequestException.class
    );
    if (request != null) {
      return requestFailure(request);
    }
    if (find(e, TimeoutException.class) != null) {
      return new BabaException(Kind.TIMEOUT, "Baba did not answer in time");
    }
    return new BabaException(
      Kind.UNREACHABLE,
      "Baba could not be reached: " + e.getClass().getSimpleName(),
      safeCause(e)
    );
  }

  /**
   * A failure while the connection is made, a refused connect or a connect that is too slow, is
   * {@link Kind#UNREACHABLE}, so that it is tried again. Any other timeout in the cause chain is {@link Kind#TIMEOUT}:
   * a read that waits too long has used the whole wait of the call. The connector's timeouts are matched by name, so
   * that the classes of a connector are not needed here: a connector's connect timeout is a {@link ConnectException}
   * (checked first), and its read timeout is named {@code ...TimeoutException}. The rest is {@link Kind#UNREACHABLE}.
   */
  private static BabaException requestFailure(
    WebClientRequestException request
  ) {
    if (
      find(request, ConnectException.class) != null ||
      find(request, HttpConnectTimeoutException.class) != null
    ) {
      return new BabaException(
        Kind.UNREACHABLE,
        "Baba could not be reached in time",
        request
      );
    }
    if (
      find(request, TimeoutException.class) != null ||
      find(request, SocketTimeoutException.class) != null ||
      find(request, HttpTimeoutException.class) != null ||
      namedTimeout(request)
    ) {
      return new BabaException(
        Kind.TIMEOUT,
        "Baba did not answer in time",
        request
      );
    }
    return new BabaException(
      Kind.UNREACHABLE,
      "Baba could not be reached: " + request.getClass().getSimpleName(),
      request
    );
  }

  /** A cause whose class name ends in {@code TimeoutException}, such as the read timeout of a connector. */
  private static boolean namedTimeout(Throwable e) {
    Throwable t = e;
    for (int depth = 0; t != null && depth < MAX_CAUSE_DEPTH; depth++) {
      if (t.getClass().getSimpleName().endsWith("TimeoutException")) {
        return true;
      }
      t = t.getCause();
    }
    return false;
  }

  /**
   * The cause of an unexpected failure, kept only when it is an I/O failure with no decoding or limit in its chain:
   * a decoder's exception can carry the body of the answer.
   */
  private static Throwable safeCause(Throwable e) {
    Throwable cause = e.getCause();
    if (!(cause instanceof IOException)) {
      return null;
    }
    if (
      find(cause, DataBufferLimitException.class) != null ||
      find(cause, WebClientResponseException.class) != null
    ) {
      return null;
    }
    return cause;
  }

  private static <X extends Throwable> X find(Throwable e, Class<X> type) {
    Throwable t = e;
    for (int depth = 0; t != null && depth < MAX_CAUSE_DEPTH; depth++) {
      if (type.isInstance(t)) {
        return type.cast(t);
      }
      t = t.getCause();
    }
    return null;
  }
}
