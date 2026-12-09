package org.entur.ror.permission;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.ConnectTimeoutException;
import java.net.URI;
import java.time.Duration;
import org.entur.ror.permission.BabaException.Kind;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.reactive.ClientHttpConnector;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.netty.http.client.HttpClient;

/**
 * The same contract and adapter cases as {@link WebClientBabaClientTest}, on the connector that a production WebClient
 * of Spring Boot uses: Reactor Netty. Netty is a test dependency only; the adapter does not reference it.
 */
class WebClientBabaClientNettyTest extends WebClientBabaClientTest {

  @Override
  protected ClientHttpConnector connector() {
    return new ReactorClientHttpConnector();
  }

  @Test
  void aNettyReadTimeoutIsATimeoutAndNotUnreachable() {
    WebClient webClient = WebClient
      .builder()
      .clientConnector(
        new ReactorClientHttpConnector(
          HttpClient.create().responseTimeout(Duration.ofMillis(200))
        )
      )
      .build();
    baba.then(StubBaba.silent(10_000));

    BabaException e = failureWithin(
      1_500,
      new WebClientBabaClient(webClient, baba.baseUrl(), Duration.ofSeconds(3))
    );

    assertEquals(Kind.TIMEOUT, e.kind());
  }

  @Test
  void aNettyConnectTimeoutIsUnreachableAndSoTriedAgain() {
    BabaException e = failure(
      clientFailingWith(
        new WebClientRequestException(
          new ConnectTimeoutException("connect timed out"),
          HttpMethod.POST,
          URI.create(baba.baseUrl()),
          HttpHeaders.EMPTY
        )
      )
    );

    assertEquals(Kind.UNREACHABLE, e.kind());
  }
}
