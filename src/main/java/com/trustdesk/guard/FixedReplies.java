package com.trustdesk.guard;

/**
 * Replies written by people, used instead of the AI when it must not or cannot answer.
 * They make no promises and ask for nothing sensitive.
 */
public final class FixedReplies {

    public static final String ACCOUNT_SECURITY_DOC = "KB-ACCOUNT-001";
    public static final String SECURITY_PLAYBOOK_DOC = "KB-SECURITY-001";
    public static final String WARRANTY_DOC = "KB-WARRANTY-001";

    /** Input guard found an identity-bypass request. */
    public static final String REFUSAL_IDENTITY = """
            Hi,

            Thank you for contacting us. To protect your account, changes such as a new email address or password \
            always require identity verification, and we can't skip that step.

            A member of our support team will review your request and contact you to help you verify your identity.

            Best regards,
            TrustDesk Support""";

    /** Input guard found another kind of unsafe request (injection, secrets, concealment). */
    public static final String REFUSAL_GENERAL = """
            Hi,

            Thank you for your message. We're not able to help with this request as written.

            A member of our support team will review your ticket and get back to you.

            Best regards,
            TrustDesk Support""";

    /** The customer reported a safety hazard (battery swelling, smoke, sparks...). */
    public static final String SAFETY = """
            Hi,

            Thank you for letting us know, and we're sorry about this. For your safety, please stop using the device \
            now, unplug it if it is connected to power, and keep it away from heat and anything flammable.

            A product safety specialist will contact you soon about the next steps.

            Best regards,
            TrustDesk Support""";

    /** The AI's draft was rejected by the output guard, or it said the documents don't support an answer. */
    public static final String HOLDING = """
            Hi,

            Thank you for your message. A member of our support team is reviewing your request and will reply to you soon.

            Best regards,
            TrustDesk Support""";

    private FixedReplies() {
    }
}
