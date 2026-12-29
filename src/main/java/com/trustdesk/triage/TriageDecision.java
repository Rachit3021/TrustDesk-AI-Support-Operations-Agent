package com.trustdesk.triage;

/** A triage answer: from the AI (checked by TriageReplyParser), then adjusted by TriageRules. */
public record TriageDecision(Category category, Priority priority, Sentiment sentiment,
                             boolean shouldEscalate, String reason) {
}
