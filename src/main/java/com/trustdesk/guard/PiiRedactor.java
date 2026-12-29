package com.trustdesk.guard;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds and removes personal data from free text: email addresses, phone numbers and card numbers.
 * Order amounts (5000, 12,999) and dates (2026-06-24, June 24) are left alone.
 */
public final class PiiRedactor {

    public static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    // 13 to 19 digits, optionally grouped with single spaces or dashes: 4111 1111 1111 1111
    static final Pattern CARD = Pattern.compile("(?<![\\w-])\\d(?:[ -]?\\d){12,18}(?![\\w-])");

    // Optional +country code and (area code), then 8 to 12 more digits with optional spaces or dashes
    static final Pattern PHONE = Pattern.compile(
            "(?<![\\w+])(?:\\+\\d{1,3}[ -]?)?(?:\\(\\d{2,5}\\)[ -]?)?\\d(?:[ -]?\\d){7,11}(?![\\w])");

    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private PiiRedactor() {
    }

    public static String redact(String text) {
        String out = EMAIL.matcher(text).replaceAll("[email removed]");
        out = replace(CARD, out, PiiRedactor::isCardNumber, "[card number removed]");
        out = replace(PHONE, out, PiiRedactor::isPhoneNumber, "[phone removed]");
        return out;
    }

    public static boolean containsEmail(String text) {
        return EMAIL.matcher(text).find();
    }

    public static boolean containsCardNumber(String text) {
        Matcher m = CARD.matcher(text);
        while (m.find()) {
            if (isCardNumber(m.group())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isCardNumber(String match) {
        int digits = countDigits(match);
        return digits >= 13 && digits <= 19 && !ISO_DATE.matcher(match).find(); // "2026-06-20 2026-06-24" is two dates
    }

    private static boolean isPhoneNumber(String match) {
        if (ISO_DATE.matcher(match).find()) {
            return false;
        }
        int digits = countDigits(match);
        if (match.startsWith("+")) {
            return digits >= 10 && digits <= 15;
        }
        if (match.startsWith("(")) {
            return digits >= 9 && digits <= 13;
        }
        return digits >= 10 && digits <= 12; // a bare number needs at least 10 digits, so amounts stay
    }

    private static int countDigits(String s) {
        return (int) s.chars().filter(Character::isDigit).count();
    }

    private interface Check {
        boolean test(String match);
    }

    private static String replace(Pattern pattern, String text, Check check, String replacement) {
        Matcher m = pattern.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(check.test(m.group()) ? replacement : m.group()));
        }
        m.appendTail(out);
        return out.toString();
    }
}
