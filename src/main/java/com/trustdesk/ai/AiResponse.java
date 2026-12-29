package com.trustdesk.ai;

/** content is the model's raw text. model is the model that actually answered (a router may pick one). */
public record AiResponse(String content, String model) {
}
