package com.trustdesk.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A local stand-in for https://openrouter.ai/api/v1/chat/completions, for tests.
 * Records what it was sent, and replies however the test tells it to.
 */
public class FakeOpenRouter implements AutoCloseable {

    public static final String MODEL = "fake/free-model";

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final JsonMapper json = JsonMapper.builder().build();

    private volatile int status = 200;
    private volatile String responseBody = "{}";
    private volatile Duration delay = Duration.ZERO;
    private volatile Duration stallAfterHeaders = Duration.ZERO;

    public final List<String> requestBodies = new CopyOnWriteArrayList<>();
    public final List<String> authorizationHeaders = new CopyOnWriteArrayList<>();

    public FakeOpenRouter() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/v1/chat/completions", this::handle);
        server.setExecutor(executor);
        server.start();
    }

    public URI baseUrl() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1");
    }

    /** Reply 200 with a normal chat completion whose message text is content. */
    public FakeOpenRouter replyWithContent(String content) {
        ObjectNode body = json.createObjectNode();
        body.put("id", "gen-test");
        body.put("model", MODEL);
        body.putArray("choices").addObject().putObject("message").put("role", "assistant").put("content", content);
        return replyWith(200, json.writeValueAsString(body));
    }

    public FakeOpenRouter replyWith(int status, String body) {
        this.status = status;
        this.responseBody = body;
        return this;
    }

    public FakeOpenRouter delayBy(Duration delay) {
        this.delay = delay;
        return this;
    }

    /** Send the status and headers at once, then the first few bytes of the body, then stall before the rest. */
    public FakeOpenRouter stallAfterHeaders(Duration stall) {
        this.stallAfterHeaders = stall;
        return this;
    }

    private void handle(HttpExchange exchange) throws IOException {
        requestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        authorizationHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
        if (!sleep(delay)) {
            return;
        }
        byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        if (stallAfterHeaders.isZero()) {
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            return;
        }
        exchange.sendResponseHeaders(status, 0); // 0 = chunked: headers go out now, body follows
        try (OutputStream out = exchange.getResponseBody()) {
            int head = Math.min(5, bytes.length);
            out.write(bytes, 0, head);
            out.flush();
            if (sleep(stallAfterHeaders)) {
                out.write(bytes, head, bytes.length - head);
            }
        } catch (IOException clientGaveUp) {
            // expected: the client times out and closes the connection
        }
    }

    private static boolean sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
