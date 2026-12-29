package com.trustdesk.ai;

/** systemPrompt holds our instructions; userPrompt holds the data, in marked sections. */
public record AiRequest(String systemPrompt, String userPrompt) {
}
