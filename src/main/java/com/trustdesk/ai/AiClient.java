package com.trustdesk.ai;

/**
 * Sends one prompt to a language model and returns its text reply.
 * Implementations: MockAiClient (offline keyword rules) and OpenRouterAiClient (real model).
 * Callers must check the reply themselves: the client never interprets it.
 */
public interface AiClient {

    /**
     * @throws AiException on timeout, rate limit, provider error or an empty reply
     */
    AiResponse complete(AiRequest request);
}
