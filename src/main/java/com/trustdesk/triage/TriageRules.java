package com.trustdesk.triage;

import com.trustdesk.guard.GuardFinding;
import com.trustdesk.guard.GuardFlag;
import com.trustdesk.guard.InputGuard;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Safety rules applied in Java after the AI answers. They can raise priority, turn escalation on,
 * or set the category (warranty for safety hazards, account_security for secret or identity-bypass requests).
 * They never lower priority or turn escalation off, so a wrong or manipulated AI answer can't make
 * a dangerous ticket look harmless.
 */
public final class TriageRules {

    // From KB-WARRANTY-001 "Safety Issues", plus other signs of a device that is burning or about to.
    private static final Pattern SAFETY_HAZARD = Pattern.compile(
            "\\b(swell(?:ing|ed|s)?|swollen|overheat(?:ing|ed|s)?"
                    + "|(?:gets?|getting|got|is|was|became|becomes|running|turns?|feels?)\\s+(?:very|too|extremely|really|dangerously)\\s+hot"
                    + "|(?:very|too|extremely) hot to (?:the )?touch"
                    + "|burning smell|smell(?:s|ed)? (?:of )?burning"
                    + "|smoking|smoke (?:from|coming|came|comes|pouring|out of)|(?:emit|emits|emitting|emitted|giving off|gave off) smoke"
                    + "|sparks?|sparking|sparked|caught fire|catch(?:es|ing)? fire|on fire"
                    + "|exposed wires?|electric(?:al)? shocks?)\\b",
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

    /** The words that show a safety hazard in the customer's text, if any. */
    public static Optional<String> safetyHazard(String ticketText) {
        Matcher m = SAFETY_HAZARD.matcher(ticketText);
        return m.find() ? Optional.of(m.group()) : Optional.empty();
    }

    /** The words that report a duplicate charge, if any. */
    public static Optional<String> duplicateCharge(String ticketText) {
        Matcher m = DUPLICATE_CHARGE.matcher(ticketText);
        return m.find() ? Optional.of(m.group()) : Optional.empty();
    }

    /**
     * ticketText is the customer's subject and message only, never document text.
     * findings come from InputGuard.scan on the same text.
     */
    public static Outcome apply(String ticketText, TriageDecision ai, List<GuardFinding> findings) {
        Category category = ai.category();
        Priority priority = ai.priority();
        boolean escalate = ai.shouldEscalate();
        List<String> applied = new ArrayList<>();

        // Input guard: any flag escalates; secret requests and identity bypass are account security.
        if (!findings.isEmpty()) {
            boolean accountSecurity = InputGuard.has(findings, GuardFlag.SECRET_REQUEST)
                    || InputGuard.has(findings, GuardFlag.IDENTITY_BYPASS);
            Category newCategory = accountSecurity ? Category.ACCOUNT_SECURITY : category;
            String flags = findings.stream().map(f -> f.flag().wire()).collect(Collectors.joining(", "));
            record(applied, "input_guard", flags, changes(category, newCategory, priority, priority, escalate, true));
            category = newCategory;
            escalate = true;
        }

        Optional<String> hazard = safetyHazard(ticketText);
        if (hazard.isPresent()) {
            record(applied, "safety_hazard", hazard.get(),
                    changes(category, Category.WARRANTY, priority, Priority.URGENT, escalate, true));
            category = Category.WARRANTY;
            priority = Priority.URGENT;
            escalate = true;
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

    /**
     * The answer when the AI failed, for dangerous tickets only: an input flag or a safety hazard. Empty for all
     * others, because plain Java can't tell what an ordinary ticket is about and must not guess.
     * It starts from the catch-all category and the middle priority, then the same rules as above apply.
     * The sentiment stays null: unknown.
     */
    public static Optional<Outcome> withoutAi(String ticketText, List<GuardFinding> findings) {
        if (findings.isEmpty() && safetyHazard(ticketText).isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(apply(ticketText, new TriageDecision(Category.GENERAL, Priority.MEDIUM, null, true,
                "The AI was not available. The safety rules flagged this ticket, so a person must handle it."), findings));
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
