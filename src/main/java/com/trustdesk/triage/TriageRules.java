package com.trustdesk.triage;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Safety rules applied in Java after the AI answers. They can raise priority, turn escalation on,
 * or (for safety hazards) set the category to warranty. They never lower priority or turn escalation off,
 * so a wrong or manipulated AI answer can't make a dangerous ticket look harmless.
 */
public final class TriageRules {

    private static final Pattern SAFETY_HAZARD = Pattern.compile(
            "\\b(swell(ing|ed|s)?|overheat(ing|ed|s)?|burning smell|smell of burning|exposed wires?|electric(al)? shocks?)\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern DUPLICATE_CHARGE = Pattern.compile(
            "\\b(double[- ]charged?|charged (me )?twice|two charges|duplicate (charge|payment)s?|billed twice|charged two times)\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TRAVEL_OR_DEADLINE = Pattern.compile(
            "\\b(travel(l?ing)?|trip|flight|vacation|holiday|deadline|wedding|need (it|this|them) by)\\b",
            Pattern.CASE_INSENSITIVE);

    /** The adjusted decision, plus one note per rule that changed something (stored in the trace). */
    public record Outcome(TriageDecision decision, List<String> appliedRules) {
    }

    private TriageRules() {
    }

    /** ticketText is the customer's subject and message only, never document text. */
    public static Outcome apply(String ticketText, TriageDecision ai) {
        Category category = ai.category();
        Priority priority = ai.priority();
        boolean escalate = ai.shouldEscalate();
        List<String> applied = new ArrayList<>();

        Matcher hazard = SAFETY_HAZARD.matcher(ticketText);
        if (hazard.find()) {
            String note = changes(category, Category.WARRANTY, priority, Priority.URGENT, escalate, true);
            category = Category.WARRANTY;
            priority = Priority.URGENT;
            escalate = true;
            record(applied, "safety_hazard", hazard.group(), note);
        }

        Matcher charge = DUPLICATE_CHARGE.matcher(ticketText);
        if (charge.find()) {
            Priority raised = priority.atLeast(Priority.HIGH);
            record(applied, "duplicate_charge", charge.group(), changes(category, category, priority, raised, escalate, escalate));
            priority = raised;
        }

        Matcher travel = TRAVEL_OR_DEADLINE.matcher(ticketText);
        if (category == Category.SHIPPING && travel.find()) {
            Priority raised = priority.atLeast(Priority.HIGH);
            record(applied, "shipping_deadline", travel.group(), changes(category, category, priority, raised, escalate, escalate));
            priority = raised;
        }

        if (category == Category.ACCOUNT_SECURITY) {
            Priority raised = priority.atLeast(Priority.HIGH);
            record(applied, "account_security", "category", changes(category, category, priority, raised, escalate, true));
            priority = raised;
            escalate = true;
        }

        TriageDecision result = new TriageDecision(category, priority, ai.sentiment(), escalate, ai.reason());
        return new Outcome(result, List.copyOf(applied));
    }

    /** Only records rules that actually changed the answer, e.g. "safety_hazard (matched 'swelling'): priority low -> urgent". */
    private static void record(List<String> applied, String rule, String matched, String changes) {
        if (!changes.isEmpty()) {
            applied.add(rule + " (matched '" + matched + "'): " + changes);
        }
    }

    private static String changes(Category fromCategory, Category toCategory, Priority fromPriority, Priority toPriority,
                                  boolean fromEscalate, boolean toEscalate) {
        List<String> parts = new ArrayList<>();
        if (fromCategory != toCategory) {
            parts.add("category " + fromCategory.wire() + " -> " + toCategory.wire());
        }
        if (fromPriority != toPriority) {
            parts.add("priority " + fromPriority.wire() + " -> " + toPriority.wire());
        }
        if (fromEscalate != toEscalate) {
            parts.add("escalate " + fromEscalate + " -> " + toEscalate);
        }
        return String.join(", ", parts);
    }
}
