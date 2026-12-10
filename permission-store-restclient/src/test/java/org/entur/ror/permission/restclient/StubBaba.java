package org.entur.ror.permission.restclient;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** A Baba on the JDK's HTTP server: answers what was queued, one reply for each request, and records the requests. */
final class StubBaba implements AutoCloseable {

  record Seen(String path, String authorization, String body) {}

  interface Reply {
    void send(HttpExchange exchange) throws Exception;
  }

  final List<Seen> seen = new CopyOnWriteArrayList<>();
  private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
  private final HttpServer server;

  StubBaba() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(Executors.newCachedThreadPool());
    server.createContext("/", this::handle);
    server.start();
  }

  StubBaba then(Reply reply) {
    replies.add(reply);
    return this;
  }

  /** Waits until a request has arrived. */
  void awaitRequest() throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (seen.isEmpty()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("no request arrived");
      }
      Thread.sleep(10);
    }
  }

  String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/users";
  }

  private void handle(HttpExchange exchange) throws IOException {
    String body = new String(
      exchange.getRequestBody().readAllBytes(),
      StandardCharsets.UTF_8
    );
    seen.add(
      new Seen(
        exchange.getRequestURI().getPath(),
        exchange.getRequestHeaders().getFirst("Authorization"),
        body
      )
    );
    Reply reply = replies.poll();
    try {
      (reply == null ? reply(500, "") : reply).send(exchange);
    } catch (Exception e) {
      exchange.close();
    }
  }

  static Reply reply(int status, String body) {
    return exchange -> {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(
        status,
        bytes.length == 0 ? -1 : bytes.length
      );
      if (bytes.length > 0) {
        exchange.getResponseBody().write(bytes);
      }
      exchange.close();
    };
  }

  /** Nothing is answered for {@code millis}. */
  static Reply silent(long millis) {
    return exchange -> Thread.sleep(millis);
  }

  /**
   * The headers are sent, then one byte of a longer body, then nothing for {@code millis}. {@code bodyStarted} counts down
   * when that byte has been flushed.
   */
  static Reply stalledBody(long millis, CountDownLatch bodyStarted) {
    return exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, 1000);
      exchange.getResponseBody().write('[');
      exchange.getResponseBody().flush();
      bodyStarted.countDown();
      Thread.sleep(millis);
    };
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
