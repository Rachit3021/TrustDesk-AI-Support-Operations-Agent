package com.trustdesk.ai;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Calls OpenRouter's OpenAI-compatible chat API: POST {baseUrl}/chat/completions.
 * The API key is only ever placed in the Authorization header. It is not logged,
 * not put in exception messages and not shown by toString().
 */
public class OpenRouterAiClient implements AiClient {

    private final HttpClient http;
    private final URI endpoint;
    private final String model;
    private final Duration timeout;
    private final String apiKey;
    private final JsonMapper json = JsonMapper.builder().build();

    public OpenRouterAiClient(URI baseUrl, String model, Duration timeout, String apiKey) {
        // Java's own error for a bad header value quotes the value, so a mistyped key would end up in the log
        if (!apiKey.matches("[\\x21-\\x7e]+")) {
            throw new IllegalStateException("OPENROUTER_API_KEY contains a space, a line break or another character "
                    + "a key can't have. Copy it again.");
        }
        this.endpoint = URI.create(baseUrl.toString().replaceAll("/+$", "") + "/chat/completions");
        this.model = model;
        this.timeout = timeout;
        this.apiKey = apiKey;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Override
    public AiResponse complete(AiRequest request) {
        HttpRequest httpRequest = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("X-Title", "TrustDesk")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody(request)))
                .build();

        // HttpRequest.timeout() only covers waiting for the response headers. A server that sends headers
        // and then stalls would hang forever. So we also put one deadline on the whole call, body included.
        CompletableFuture<HttpResponse<String>> call = http.sendAsync(httpRequest, HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> response;
        try {
            response = call.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            call.cancel(true);
            throw timeoutError();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof HttpTimeoutException) {
                throw timeoutError();
            }
            String cause = e.getCause() == null ? "unknown" : e.getCause().getClass().getSimpleName();
            throw new AiException(AiException.Kind.PROVIDER_ERROR, "Could not reach the AI provider (" + cause + ").");
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            throw new AiException(AiException.Kind.PROVIDER_ERROR, "The AI call was interrupted.");
        }

        int status = response.statusCode();
        if (status == 429) {
            throw new AiException(AiException.Kind.RATE_LIMITED,
                    "The AI provider is rate limiting requests (HTTP 429). Try again later.");
        }
        if (status < 200 || status > 299) {
            throw new AiException(AiException.Kind.PROVIDER_ERROR, "The AI provider returned HTTP " + status + ".");
        }
        return parseResponse(response.body());
    }

    private AiException timeoutError() {
        return new AiException(AiException.Kind.TIMEOUT,
                "The AI provider did not finish its reply within " + timeout.toSeconds() + " seconds.");
    }

    private String requestBody(AiRequest request) {
        ObjectNode body = json.createObjectNode();
        body.put("model", model);
        body.put("temperature", 0);
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", request.systemPrompt());
        messages.addObject().put("role", "user").put("content", request.userPrompt());
        // Ask for a JSON object; providers that can't do this simply ignore it. We still validate the reply.
        body.putObject("response_format").put("type", "json_object");
        return json.writeValueAsString(body);
    }

    private AiResponse parseResponse(String body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException e) {
            throw new AiException(AiException.Kind.PROVIDER_ERROR, "The AI provider sent a response that is not JSON.");
        }

        // OpenRouter can report an upstream error inside a 200 response
        JsonNode error = root.path("error");
        if (!error.isMissingNode() && !error.isNull()) {
            if (error.path("code").asInt(0) == 429) {
                throw new AiException(AiException.Kind.RATE_LIMITED,
                        "The AI provider is rate limiting requests (HTTP 429). Try again later.");
            }
            throw new AiException(AiException.Kind.PROVIDER_ERROR,
                    "The AI provider reported an error: " + error.path("message").asString("unknown error"));
        }

        String answeredBy = root.path("model").asString(model);
        JsonNode content = root.path("choices").path(0).path("message").path("content");
        if (!content.isString() || content.asString().isBlank()) {
            throw new AiException(AiException.Kind.INVALID_RESPONSE, "The AI reply had no message content.",
                    answeredBy, null);
        }
        return new AiResponse(content.asString(), answeredBy);
    }

    @Override
    public String toString() {
        return "OpenRouterAiClient[endpoint=" + endpoint + ", model=" + model + "]"; // no key
    }
}
