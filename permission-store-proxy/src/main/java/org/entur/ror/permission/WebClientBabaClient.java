package org.entur.ror.permission;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import org.entur.ror.permission.BabaException.Kind;
import org.rutebanken.helper.organisation.RoleAssignment;
import org.springframework.core.ResolvableType;
import org.springframework.core.codec.AbstractDataBufferDecoder;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.codec.DecoderHttpMessageReader;
import org.springframework.http.codec.HttpMessageReader;
import org.springframework.web.reactive.function.BodyExtractors;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;

/**
 * A {@link BabaClient} on Spring's {@code WebClient}: {@code POST <uri>/roleAssignments} and
 * {@code POST <uri>/authenticatedUser} with the claims of the user. A relative {@code uri} (such as {@code /users}) is
 * resolved against the base URL of the WebClient. The WebClient supplies the connector and the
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

  private static final int DEFAULT_MAX_IN_MEMORY_SIZE = 256 * 1024;

  private final WebClient webClient;
  private final String baseUrl;
  private final Duration timeout;

  public WebClientBabaClient(WebClient webClient, String uri) {
    this(webClient, uri, BabaClients.DEFAULT_TIMEOUT);
  }

  public WebClientBabaClient(
    WebClient webClient,
    String uri,
    Duration timeout
  ) {
    this.webClient = webClient;
    this.baseUrl = BabaClients.withoutTrailingSlashes(uri);
    this.timeout = timeout;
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

  private <T> T ask(
    String path,
    AuthenticatedUser user,
    Function<BabaAnswer, T> parse
  ) {
    byte[] body = BabaWireFormat
      .requestBody(user)
      .getBytes(StandardCharsets.UTF_8);
    Mono<T> call = webClient
      .post()
      .uri(baseUrl, builder -> builder.path(path).build())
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
      throw WebClientFailures.of(e);
    }
  }

  /**
   * The status decides the kind before the body is read. An error body is cancelled, not drained: the WebClient's
   * {@code exchangeToMono} drains an unread body before it propagates an error, and a stalled error body would then
   * hold the error until the timeout. The body of an answer is read as bytes, so that Spring never parses the
   * Content-Type header and never logs the text of the body.
   */
  private static Mono<BabaAnswer> answer(ClientResponse response) {
    HttpStatusCode code = response.statusCode();
    int status = code.value();
    if (!code.is2xxSuccessful()) {
      Disposable cancelled = response
        .body(BodyExtractors.toDataBuffers())
        .subscribe(DataBufferUtils::release);
      cancelled.dispose();
      return Mono.error(BabaException.forStatus(status));
    }
    return DataBufferUtils
      .join(response.body(BodyExtractors.toDataBuffers()), codecLimit(response))
      .map(buffer -> {
        try {
          byte[] bytes = new byte[buffer.readableByteCount()];
          buffer.read(bytes);
          return new BabaAnswer(
            status,
            new String(bytes, StandardCharsets.UTF_8)
          );
        } finally {
          DataBufferUtils.release(buffer);
        }
      })
      .defaultIfEmpty(new BabaAnswer(status, ""));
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
}
