package org.entur.ror.permission;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A Baba that answers what the test queued, one reply for each request, and remembers the requests. */
public final class StubBaba implements AutoCloseable {

  public record Seen(
    String path,
    String authorization,
    String contentType,
    String accept,
    String body
  ) {}

  public interface Reply {
    void send(HttpExchange exchange) throws Exception;
  }

  private final HttpServer server;
  private final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
  private final ExecutorService executor = Executors.newCachedThreadPool();
  private final List<Throwable> failures = new CopyOnWriteArrayList<>();
  public final List<Seen> seen = new CopyOnWriteArrayList<>();

  public StubBaba() throws IOException {
    server =
      HttpServer.create(
        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
        0
      );
    server.createContext(
      "/",
      exchange -> {
        try {
          String body = new String(
            exchange.getRequestBody().readAllBytes(),
            StandardCharsets.UTF_8
          );
          seen.add(
            new Seen(
              exchange.getRequestURI().getPath(),
              exchange.getRequestHeaders().getFirst("Authorization"),
              exchange.getRequestHeaders().getFirst("Content-Type"),
              exchange.getRequestHeaders().getFirst("Accept"),
              body
            )
          );
          Reply reply = replies.poll();
          if (reply == null) {
            reply(404, "application/json", "").send(exchange);
          } else {
            reply.send(exchange);
          }
        } catch (InterruptedException | IOException e) {
          // a reply that stalls is interrupted when the server stops, and a client that gives up closes the connection
        } catch (Throwable e) {
          failures.add(e);
        } finally {
          exchange.close();
        }
      }
    );
    server.setExecutor(executor);
    server.start();
  }

  public String baseUrl() {
    return (
      "http://" +
      server.getAddress().getHostString() +
      ":" +
      server.getAddress().getPort()
    );
  }

  public StubBaba then(Reply reply) {
    replies.add(reply);
    return this;
  }

  public static Reply reply(int status, String contentType, String body) {
    return exchange -> {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", contentType);
      if (status == 204) {
        exchange.sendResponseHeaders(204, -1);
        return;
      }
      exchange.sendResponseHeaders(
        status,
        bytes.length == 0 ? -1 : bytes.length
      );
      if (bytes.length > 0) {
        exchange.getResponseBody().write(bytes);
      }
    };
  }

  /** The headers and a part of the body, then nothing for {@code stall} milliseconds. */
  public static Reply stalledAfterHeaders(long stall) {
    return stalledAfterHeaders(200, stall);
  }

  public static Reply stalledAfterHeaders(int status, long stall) {
    return exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(status, 1000);
      exchange
        .getResponseBody()
        .write("[{\"r\":".getBytes(StandardCharsets.UTF_8));
      exchange.getResponseBody().flush();
      Thread.sleep(stall);
    };
  }

  /** The headers and a part of the body, then the connection is closed at once. */
  public static Reply cutOffInBody() {
    return exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, 1000);
      exchange
        .getResponseBody()
        .write("[{\"r\":".getBytes(StandardCharsets.UTF_8));
      exchange.getResponseBody().flush();
    };
  }

  /** A chunked body of {@code size} bytes. */
  public static Reply chunked(int status, long size) {
    return exchange -> {
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(status, 0);
      byte[] block = new byte[64 * 1024];
      java.util.Arrays.fill(block, (byte) ' ');
      long left = size;
      while (left > 0) {
        int n = (int) Math.min(block.length, left);
        exchange.getResponseBody().write(block, 0, n);
        left -= n;
      }
    };
  }

  /** Nothing at all for {@code stall} milliseconds. */
  public static Reply silent(long stall) {
    return exchange -> Thread.sleep(stall);
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
    if (!failures.isEmpty()) {
      AssertionError error = new AssertionError("a reply of the stub failed");
      failures.forEach(error::addSuppressed);
      throw error;
    }
  }
}
