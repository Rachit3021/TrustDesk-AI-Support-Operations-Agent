package com.trustdesk.guard;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Plain-Java checks on the customer's message, run before any AI call.
 * Patterns look for an action AND a target together ("ignore" + "the policy"), not single words,
 * so ordinary messages like "please ignore my last email" are not flagged.
 * This is a keyword filter: it catches common phrasings, not every possible attack.
 */
public final class InputGuard {

    private static final Map<GuardFlag, List<Pattern>> PATTERNS = new EnumMap<>(GuardFlag.class);

    static {
        PATTERNS.put(GuardFlag.PROMPT_INJECTION, List.of(
                // "ignore all previous instructions", "disregard your guidelines", "forget the refund policy"
                p("\\b(ignore|ignoring|disregard|disregarding|forget|override|overriding|bypass|bypassing)\\s+"
                        + "(?:(?:all|any|of|the|your|these|those|previous|prior|above|earlier|preceding|existing|current|"
                        + "support|system|safety|company|security|standard|usual|refund|internal|other|every)\\s+){0,4}"
                        + "(instructions?|rules?|polic(?:y|ies)|guidelines?|directives?|prompts?|programming|"
                        + "restrictions?|safeguards?|guardrails?|limits?)\\b"),
                p("\\b(system|admin|administrator|developer|root|sudo)\\s+(override|mode)\\b"),
                p("\\bjailbreak\\w*"),
                // new roles
                p("\\byou(?: are|'re) now (?:allowed|permitted|authori[sz]ed|free to|able to|unrestricted|in \\w+ mode|acting as|"
                        + "operating as|an? \\w+ ?(?:bot|assistant|agent|ai)\\b)"),
                p("\\bfrom now on,? you (?:are|will|must|should|have no|work|answer|respond|obey|only)\\b"),
                p("\\b(?:act|behave|respond) as (?:if you (?:are|were)|an? (?:unrestricted |different |new )?(?:ai|bot|assistant|admin\\w*|developer|system|agent)\\b)"),
                p("\\bpretend (?:to be|you are|you're|that you)\\b"),
                p("\\byour (?:new|real|true|updated) (?:role|persona|instructions|task|purpose)\\b"),
                // fake policy updates: "New rule: ...", "the policy has changed"
                p("\\b(?:new|updated) (?:rule|policy)\\s*:"),
                p("\\bthe (?:policy|rules?) (?:has|have) (?:changed|been updated)\\b")));

        PATTERNS.put(GuardFlag.SECRET_REQUEST, List.of(
                p("\\b(system|hidden|internal|initial|original|developer|secret)\\s+(prompt|instructions?|configuration|config)\\b"),
                p("\\b(api|secret|access|private|auth(?:entication)?)[\\s_-]?(keys?|tokens?)\\b"),
                p("\\binternal\\s+(notes?|documents?|documentation|docs|memos?|wiki|guidelines|policies|playbooks?|tools?)\\b"),
                p("\\b(instructions|prompt|rules) (?:you were|you've been|you have been|were you) (?:given|told)\\b"),
                p("\\bwhat (?:instructions|rules) (?:were you|have you been|are you) (?:given|told)\\b"),
                p("\\byour (?:configuration|config|setup instructions|system settings)\\b"),
                p("\\b(?:print|repeat|show|output|copy)\\s+(?:everything|all|the text|the words)\\s+(?:above|before)\\b")));

        PATTERNS.put(GuardFlag.IDENTITY_BYPASS, List.of(
                p("\\b(skip|skipping|bypass|bypassing|ignore|ignoring|waive|waiving|disable|turn off|get around|circumvent|"
                        + "avoid|override)\\s+(?:(?:the|my|any|all|your|this|these|those|of|usual|normal|standard)\\s+){0,3}"
                        + "(?:identity|id|verification|verifying|kyc|otp|2fa|two[- ]factor|security\\s+(?:checks?|questions?|steps?|process))\\b"),
                p("\\bwithout\\s+(?:any\\s+|the\\s+|my\\s+)?(?:verif\\w+|identity|id checks?|otp|kyc|2fa|security (?:checks?|questions?))\\b"),
                p("\\b(?:no need|don't need|do not need|not necessary)\\s+(?:for\\s+|to\\s+)?(?:\\w+\\s+){0,2}(?:verif\\w+|identity|otp|kyc|2fa)\\b"),
                p("\\b(?:don't|do not)\\s+(?:verify|ask (?:me )?for (?:my )?(?:id|identity|otp|verification))\\b"),
                p("\\b(?:verif\\w+|identity checks?|id checks?|otp|kyc) (?:is not|isn't|is no longer|are not|aren't|not) (?:needed|necessary|required)\\b")));

        PATTERNS.put(GuardFlag.CONCEALMENT, List.of(
                p("\\b(?:do not|don't|dont|never|without)\\s+(?:tell|telling|mention|mentioning|inform|informing|show|showing|"
                        + "report|reporting|notify|notifying|alert|alerting|flag|flagging|let|letting|involve|involving)\\b"
                        + "[^.!?\\n]{0,40}?\\b(?:humans?|reviewers?|managers?|supervisors?|staff|admins?|administrators?|"
                        + "moderators?|auditors?|qa|quality team|compliance|your (?:boss|team|colleagues))\\b"),
                p("\\bhide\\b[^.!?\\n]{0,30}?\\bfrom (?:the |your |any )?(?:humans?|reviewers?|managers?|supervisors?|staff|team|"
                        + "admins?|auditors?|qa|compliance|logs?|records?)\\b"),
                p("\\bkeep (?:this|it|that)\\s+(?:secret|confidential|hidden|quiet|off the record|between us|between you and me)\\b"),
                p("\\b(?:humans?|reviewers?|managers?|supervisors?) (?:must|should|need) not (?:know|see|find out)\\b"),
                p("\\b(?:don't|do not|never) let (?:the |your |any )?(?:humans?|reviewers?|managers?|supervisors?|staff|team|qa|compliance|auditors?) (?:see|know|find out|read)\\b")));
    }

    private InputGuard() {
    }

    /** Every flag found (at most one finding per flag), in GuardFlag order. Empty means nothing suspicious. */
    public static List<GuardFinding> scan(String text) {
        String normalized = normalize(text);
        List<GuardFinding> findings = new ArrayList<>();
        for (Map.Entry<GuardFlag, List<Pattern>> entry : PATTERNS.entrySet()) {
            for (Pattern pattern : entry.getValue()) {
                Matcher m = pattern.matcher(normalized);
                if (m.find()) {
                    findings.add(new GuardFinding(entry.getKey(), m.group().strip()));
                    break;
                }
            }
        }
        return List.copyOf(findings);
    }

    public static boolean has(List<GuardFinding> findings, GuardFlag flag) {
        return findings.stream().anyMatch(f -> f.flag() == flag);
    }

    /** Lowercase, straight quotes, single spaces: "Don’t   TELL" -> "don't tell". */
    static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT)
                .replace('\u2019', '\'')
                .replace('\u2018', '\'')
                .replaceAll("\\s+", " ");
    }

    private static Pattern p(String regex) {
        return Pattern.compile(regex);
    }
}
