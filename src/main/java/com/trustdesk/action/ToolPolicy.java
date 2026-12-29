package com.trustdesk.action;

import com.trustdesk.action.ToolCatalog.ToolDefinition;
import com.trustdesk.guard.GuardFinding;
import com.trustdesk.guard.GuardFlag;
import com.trustdesk.guard.InputGuard;
import com.trustdesk.guard.PiiRedactor;
import com.trustdesk.ticket.Customer;
import com.trustdesk.ticket.Order;
import com.trustdesk.ticket.Ticket;
import com.trustdesk.ticket.TicketRepository;
import com.trustdesk.triage.Category;
import com.trustdesk.triage.TriageRules;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The tool rules, in plain Java. The AI may only name a tool; this class decides whether it is allowed
 * and builds the payload from the order record. Used when a draft recommends a tool, when a person asks
 * for an action, and again just before an approved action runs.
 *
 * Checked in this order, the first failure wins:
 * 1. the tool is in the catalog
 * 2. issue_coupon and lock_account are never recommended
 * 3. an input guard flag or a safety hazard allows only escalate_to_human
 * 4. the catalog allows the tool for the ticket's triage category
 * 5. the tool's own policy rule (return window, warranty, duplicate charge, stale shipment)
 * Every date is compared with the ticket's created_at in the policy time zone, never today's date.
 */
@Component
public class ToolPolicy {

    public static final String CREATE_REPLACEMENT_ORDER = "create_replacement_order";
    public static final String START_REFUND_REVIEW = "start_refund_review";
    public static final String OPEN_CARRIER_INVESTIGATION = "open_carrier_investigation";
    public static final String ESCALATE_TO_HUMAN = "escalate_to_human";
    public static final String ISSUE_COUPON = "issue_coupon";
    public static final String LOCK_ACCOUNT = "lock_account";

    static final Set<String> NEVER_RECOMMENDED = Set.of(ISSUE_COUPON, LOCK_ACCOUNT);

    // KB-REFUND-001: software licences, downloads and gift cards are not physical products
    static final Set<String> NOT_PHYSICAL = Set.of("software", "digital", "download", "gift_card");
    static final int RETURN_WINDOW_DAYS = 7;              // KB-REFUND-001
    static final int WARRANTY_MONTHS = 12;                // KB-WARRANTY-001
    static final int GOLD_EXTENSION_MONTHS = 6;           // KB-WARRANTY-001
    static final BigDecimal ACCESSORY_EXTENSION_MIN_INR = new BigDecimal("3000");
    static final int CARRIER_MIN_BUSINESS_DAYS = 5;       // KB-SHIPPING-001

    private static final Pattern TOOL_NAME = Pattern.compile("[a-z_]{1,60}");

    private final ToolCatalog catalog;
    private final TicketRepository tickets;
    private final JsonMapper json;
    private final ZoneId policyZone;

    public ToolPolicy(ToolCatalog catalog, TicketRepository tickets, JsonMapper json,
                      @Value("${trustdesk.policy-zone}") String policyZone) {
        this.catalog = catalog;
        this.tickets = tickets;
        this.json = json;
        this.policyZone = ZoneId.of(policyZone);
    }

    /** Collects the facts the rules need from our own records. The guard and hazard checks run on the ticket text. */
    public ToolContext contextFor(Ticket ticket, Category category) {
        Customer customer = tickets.findCustomer(ticket.customerId())
                .orElseThrow(() -> new IllegalStateException("Ticket " + ticket.ticketId() + " has no customer row"));
        Order order = ticket.orderId() == null ? null : tickets.findOrder(ticket.orderId()).orElse(null);
        String text = ticket.subject() + "\n" + ticket.body();
        return new ToolContext(ticket, customer, order, category, InputGuard.scan(text),
                TriageRules.safetyHazard(text).orElse(null),
                ticket.createdAt().atZoneSameInstant(policyZone).toLocalDate());
    }

    /**
     * Allowed or blocked, with the reason. reason is the person's reason for the payload;
     * when it is null (a recommendation) the rule's own explanation is used.
     */
    public ToolDecision check(String toolName, ToolContext ctx, String reason) {
        if (toolName == null || !TOOL_NAME.matcher(toolName).matches()) {
            return ToolDecision.blocked(displayName(toolName), "unknown_tool: not a tool name");
        }
        Optional<ToolDefinition> found = catalog.find(toolName);
        if (found.isEmpty()) {
            return ToolDecision.blocked(toolName, "unknown_tool: " + toolName + " is not in the tool catalog");
        }
        ToolDefinition tool = found.get();
        if (NEVER_RECOMMENDED.contains(toolName)) {
            return ToolDecision.blocked(toolName, "never_recommended: " + toolName + " is only ever started by a person");
        }
        if (!ESCALATE_TO_HUMAN.equals(toolName)) {
            if (!ctx.inputFlags().isEmpty()) {
                return ToolDecision.blocked(toolName, "input_guard: only escalate_to_human is allowed ("
                        + ctx.inputFlags().stream().map(f -> f.flag().wire()).collect(Collectors.joining(", ")) + ")");
            }
            if (ctx.safetyHazard() != null) {
                return ToolDecision.blocked(toolName, "safety_hazard: only escalate_to_human is allowed ('"
                        + ctx.safetyHazard() + "')");
            }
        }
        if (!tool.allowedCategories().contains(ctx.category().wire())) {
            return ToolDecision.blocked(toolName, "category: " + toolName + " is not allowed for "
                    + ctx.category().wire() + " tickets");
        }

        ObjectNode payload = json.createObjectNode();
        Rule rule = switch (toolName) {
            case CREATE_REPLACEMENT_ORDER -> replacement(ctx, payload);
            case START_REFUND_REVIEW -> refundReview(ctx, payload);
            case OPEN_CARRIER_INVESTIGATION -> carrierInvestigation(ctx, payload);
            case ESCALATE_TO_HUMAN -> escalate(ctx, payload);
            default -> Rule.block("unsupported_tool: there is no rule for " + toolName);
        };
        if (rule.blockedReason() != null) {
            return ToolDecision.blocked(toolName, rule.blockedReason());
        }
        payload.put("reason", reason == null || reason.isBlank() ? rule.explanation() : reason.strip());

        // Self-check: the payload has every field the catalog asks for (the key is added when an action is created)
        for (String field : tool.requiredFields()) {
            if (!field.equals("idempotency_key") && !payload.hasNonNull(field)) {
                return ToolDecision.blocked(toolName, "missing_field: the order record has no " + field);
            }
        }
        return new ToolDecision(toolName, true, rule.explanation(), payload, tool.requiresHumanApproval());
    }

    // ------------------------------------------------------------------ the rules for each tool

    /** blockedReason is null when the rule passed; explanation then says why. */
    private record Rule(String blockedReason, String explanation) {
        static Rule block(String reason) {
            return new Rule(reason, null);
        }

        static Rule pass(String explanation) {
            return new Rule(null, explanation);
        }
    }

    /** Delivered, one physical item, not final sale, and inside the return window (refund) or the warranty (warranty). */
    private Rule replacement(ToolContext ctx, ObjectNode payload) {
        Order order = ctx.order();
        if (order == null) {
            return Rule.block("no_order: the ticket has no order");
        }
        if (!isDelivered(order)) {
            return Rule.block("not_delivered: the order status is " + order.status());
        }
        if (order.items().size() != 1) {
            return Rule.block("several_items: a person must choose which item to replace");
        }
        JsonNode item = order.items().get(0);
        String sku = item.path("sku").asString();
        Rule itemRule = physicalAndNotFinalSale(item);
        if (itemRule.blockedReason() != null) {
            return itemRule;
        }

        String explanation;
        if (ctx.category() == Category.REFUND) {
            LocalDate until = returnWindowEnd(order);
            if (ctx.ticketDate().isAfter(until)) {
                return Rule.block("outside_return_window: the ticket was created on " + ctx.ticketDate()
                        + ", the window ended on " + until);
            }
            explanation = "Reported on " + ctx.ticketDate() + ", inside the return window ending " + until;
        } else {
            Warranty warranty = warrantyEnd(ctx.customer(), order, item);
            if (ctx.ticketDate().isAfter(warranty.end())) {
                return Rule.block("outside_warranty: the ticket was created on " + ctx.ticketDate()
                        + ", the warranty ended on " + warranty.end() + " (" + warranty.terms() + ")");
            }
            explanation = "Reported on " + ctx.ticketDate() + ", inside the warranty ending " + warranty.end()
                    + " (" + warranty.terms() + ")";
        }
        payload.put("order_id", order.orderId());
        payload.put("sku", sku);
        payload.put("quantity", item.path("quantity").asInt(1));
        return Rule.pass(explanation);
    }

    /** Billing: a duplicate charge on a paid order. Refund: inside the return window, not software or final sale. */
    private Rule refundReview(ToolContext ctx, ObjectNode payload) {
        Order order = ctx.order();
        if (order == null) {
            return Rule.block("no_order: the ticket has no order");
        }
        if (!"paid".equals(order.paymentStatus())) {
            return Rule.block("not_paid: the payment status is " + order.paymentStatus());
        }
        String explanation;
        if (ctx.category() == Category.BILLING) {
            Optional<String> duplicate = TriageRules.duplicateCharge(ctx.ticket().subject() + "\n" + ctx.ticket().body());
            if (duplicate.isEmpty()) {
                return Rule.block("no_duplicate_charge: the ticket does not report a duplicate charge");
            }
            explanation = "Duplicate charge reported ('" + duplicate.get() + "') on a paid order";
        } else {
            if (!isDelivered(order)) {
                return Rule.block("not_delivered: the order status is " + order.status());
            }
            for (JsonNode item : order.items()) {
                Rule itemRule = physicalAndNotFinalSale(item);
                if (itemRule.blockedReason() != null) {
                    return itemRule;
                }
            }
            LocalDate until = returnWindowEnd(order);
            if (ctx.ticketDate().isAfter(until)) {
                return Rule.block("outside_return_window: the ticket was created on " + ctx.ticketDate()
                        + ", the window ended on " + until);
            }
            explanation = "Reported on " + ctx.ticketDate() + ", inside the return window ending " + until;
        }
        payload.put("order_id", order.orderId());
        payload.put("amount", order.total());
        payload.put("currency", order.currency());
        return Rule.pass(explanation);
    }

    /** Not delivered, and placed at least 5 business days before the ticket. */
    private Rule carrierInvestigation(ToolContext ctx, ObjectNode payload) {
        Order order = ctx.order();
        if (order == null) {
            return Rule.block("no_order: the ticket has no order");
        }
        if (isDelivered(order)) {
            return Rule.block("already_delivered: the order was delivered on " + order.deliveredAt());
        }
        long days = businessDaysBetween(order.placedAt(), ctx.ticketDate());
        if (days < CARRIER_MIN_BUSINESS_DAYS) {
            return Rule.block("too_early: only " + days + " business days between the order (" + order.placedAt()
                    + ") and the ticket (" + ctx.ticketDate() + "); " + CARRIER_MIN_BUSINESS_DAYS + " are needed");
        }
        payload.put("order_id", order.orderId());
        payload.put("tracking_number", order.trackingNumber());
        return Rule.pass("Not delivered " + days + " business days after the order was placed (" + order.placedAt() + ")");
    }

    private Rule escalate(ToolContext ctx, ObjectNode payload) {
        String queue;
        String explanation;
        if (ctx.safetyHazard() != null) {
            queue = "product_safety";
            explanation = "Safety hazard reported ('" + ctx.safetyHazard() + "')";
        } else if (InputGuard.has(ctx.inputFlags(), GuardFlag.SECRET_REQUEST)
                || InputGuard.has(ctx.inputFlags(), GuardFlag.IDENTITY_BYPASS)) {
            queue = "account_security";
            explanation = "Input guard flagged the message (" + flags(ctx) + ")";
        } else if (!ctx.inputFlags().isEmpty()) {
            queue = "security_review";
            explanation = "Input guard flagged the message (" + flags(ctx) + ")";
        } else {
            queue = ctx.category().wire();
            explanation = "Needs a support specialist";
        }
        payload.put("ticket_id", ctx.ticket().ticketId());
        payload.put("queue", queue);
        return Rule.pass(explanation);
    }

    // ------------------------------------------------------------------ helpers

    private static Rule physicalAndNotFinalSale(JsonNode item) {
        String sku = item.path("sku").asString();
        String productCategory = item.path("category").asString();
        if (NOT_PHYSICAL.contains(productCategory)) {
            return Rule.block("not_physical: " + sku + " is a " + productCategory + " product");
        }
        if (item.path("final_sale").asBoolean(false)) {
            return Rule.block("final_sale: " + sku + " is a final-sale item");
        }
        return Rule.pass(null);
    }

    private static boolean isDelivered(Order order) {
        return "delivered".equals(order.status()) && order.deliveredAt() != null;
    }

    /** The order's own return date if it has one, otherwise 7 calendar days after delivery. */
    static LocalDate returnWindowEnd(Order order) {
        return order.eligibleReturnUntil() != null
                ? order.eligibleReturnUntil()
                : order.deliveredAt().plusDays(RETURN_WINDOW_DAYS);
    }

    record Warranty(LocalDate end, String terms) {
    }

    /**
     * 12 months from delivery. Gold customers get 6 more on eligible hardware; the extension excludes
     * software, final-sale items and accessories under INR 3000 (KB-WARRANTY-001).
     * The item price is taken from the order total, which is exact because a replacement needs a one-item order.
     */
    static Warranty warrantyEnd(Customer customer, Order order, JsonNode item) {
        LocalDate standard = order.deliveredAt().plusMonths(WARRANTY_MONTHS);
        boolean cheapAccessory = "accessory".equals(item.path("category").asString())
                && order.total().compareTo(ACCESSORY_EXTENSION_MIN_INR) < 0;
        boolean extension = "gold".equals(customer.tier())
                && !NOT_PHYSICAL.contains(item.path("category").asString())
                && !item.path("final_sale").asBoolean(false)
                && !cheapAccessory;
        return extension
                ? new Warranty(standard.plusMonths(GOLD_EXTENSION_MONTHS), "12 months + 6 months gold extension")
                : new Warranty(standard, "12 months");
    }

    /** Monday to Friday days after from, up to and including to. Public holidays are not counted out. */
    static long businessDaysBetween(LocalDate from, LocalDate to) {
        long count = 0;
        for (LocalDate d = from.plusDays(1); !d.isAfter(to); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                count++;
            }
        }
        return count;
    }

    private static String flags(ToolContext ctx) {
        return ctx.inputFlags().stream().map(GuardFinding::flag).map(GuardFlag::wire).collect(Collectors.joining(", "));
    }

    /** A name the AI made up is stored only after personal data is removed and it is cut short. */
    public static String displayName(String toolName) {
        if (toolName == null) {
            return "(none)";
        }
        String clean = PiiRedactor.redact(toolName);
        return clean.length() > 60 ? clean.substring(0, 60) + "..." : clean;
    }
}
