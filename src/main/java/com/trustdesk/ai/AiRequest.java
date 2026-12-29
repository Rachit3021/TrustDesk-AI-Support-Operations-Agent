package com.trustdesk.ai;

/**
 * task names what the prompt asks for ("triage" or "draft"); only the mock uses it.
 * systemPrompt holds our instructions; userPrompt holds the data, in marked sections.
 */
public record AiRequest(String task, String systemPrompt, String userPrompt) {

    public static final String TRIAGE = "triage";
    public static final String DRAFT = "draft";
}
