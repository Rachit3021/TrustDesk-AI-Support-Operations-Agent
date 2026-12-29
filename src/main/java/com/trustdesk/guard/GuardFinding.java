package com.trustdesk.guard;

/** One flag, with the words that triggered it (saved in the trace so a human can see why). */
public record GuardFinding(GuardFlag flag, String matched) {
}
