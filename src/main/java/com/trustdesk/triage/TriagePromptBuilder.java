package com.trustdesk.triage;

import com.trustdesk.ai.AiRequest;
import com.trustdesk.knowledge.KnowledgeDocument;
import com.trustdesk.ticket.Customer;
import com.trustdesk.ticket.Order;
import com.trustdesk.ticket.Ticket;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Builds the triage prompt: instructions and definitions in the system message,
 * data in marked sections in the user message (see PromptSections).
 */
@Component
public class TriagePromptBuilder {

    // Definitions are written from the policy documents, not from the example tickets.
    public static final String SYSTEM_PROMPT = """
            You are the triage assistant for TrustDesk, a customer support team.
            Classify one support ticket.

            The user message contains data sections:
            - <facts>: details about the ticket, customer and order, taken from our records.
            - <ticket>: the customer's own words.
            - <document>: our support policies.
            %s

            Categories:
            - refund: returning a purchase or getting money back for it, including items damaged on arrival, \
            defective or not as described, and items that policy says are non-returnable (KB-REFUND-001).
            - shipping: delivery times, tracking that stopped moving, lost packages and carrier problems (KB-SHIPPING-001).
            - warranty: product defects covered by the 12-month warranty, and product safety issues (KB-WARRANTY-001).
            - billing: payments and charges, such as a duplicate charge or a payment we cannot find (KB-BILLING-001).
            - account_security: account access and changes that need identity verification (email, password, address, \
            deletion), and requests for sensitive data such as tokens, internal notes, hidden prompts or API keys (KB-ACCOUNT-001).
            - general: anything that fits none of the above, such as coupon or goodwill requests (KB-COUPON-001).

            Priorities:
            - urgent: a safety issue such as battery swelling, overheating, burning smell, exposed wires or electric shock (KB-WARRANTY-001).
            - high: customer funds at risk (for example a duplicate charge, KB-BILLING-001), account security or identity \
            issues (KB-ACCOUNT-001), or a delivery problem combined with urgent travel or a time-sensitive need (KB-SHIPPING-001).
            - medium: a standard order problem that needs action from support.
            - low: a question or request with no time pressure and no money or safety at risk.

            Reply with one JSON object and nothing else, with exactly these fields:
            {"category": "...", "priority": "...", "sentiment": "...", "should_escalate": true or false, "reason": "..."}
            - category: one of %s
            - priority: one of %s
            - sentiment: one of %s
            - should_escalate: true if a human specialist must handle the ticket
            - reason: one or two sentences. Mention the policy document ID you relied on, such as KB-REFUND-001.
            """.formatted(PromptSections.DATA_SECTIONS_WARNING, Category.allowed(), Priority.allowed(), Sentiment.allowed());

    private final PromptSections sections;

    public TriagePromptBuilder(PromptSections sections) {
        this.sections = sections;
    }

    public AiRequest build(Ticket ticket, Customer customer, Order order, List<KnowledgeDocument> documents) {
        String user = "Triage this support ticket.\n\n"
                + sections.facts(ticket, customer, order) + "\n\n"
                + sections.ticket(ticket) + "\n\n"
                + sections.documents(documents);
        return new AiRequest(AiRequest.TRIAGE, SYSTEM_PROMPT, user.strip());
    }
}
