package com.trustdesk.ticket;

import com.trustdesk.TestTickets;
import com.trustdesk.TrustDeskTest;
import com.trustdesk.action.ToolActionService;
import com.trustdesk.auth.AuthUser;
import com.trustdesk.draft.DraftService;
import com.trustdesk.triage.TriageService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The stage shown for each ticket in the list follows the real work on it. */
@TrustDeskTest
class TicketListTest {

    private static final AuthUser AGENT = new AuthUser("list.agent", AuthUser.Role.AGENT);
    private static final AuthUser MANAGER = new AuthUser("list.manager", AuthUser.Role.MANAGER);

    @Autowired JdbcTemplate jdbc;
    @Autowired TicketController controller;
    @Autowired TriageService triage;
    @Autowired DraftService drafts;
    @Autowired ToolActionService actions;
    @Autowired JsonMapper json;

    private TicketListItem item(String id) {
        return controller.listTickets().stream().filter(t -> t.ticket().ticketId().equals(id)).findFirst().orElseThrow();
    }

    private UUID request(String ticket) {
        return actions.request(new ToolActionService.CreateRequest(ticket, "create_replacement_order", "Cracked",
                "list-" + UUID.randomUUID()), AGENT).action().actionId();
    }

    @Test
    void theStageFollowsTheWork() {
        String id = TestTickets.copy(jdbc, "tkt_9001");
        assertThat(item(id).stage()).isEqualTo("needs_triage");
        assertThat(item(id).category()).isNull();

        triage.triage(id);
        assertThat(item(id).stage()).isEqualTo("needs_draft");
        assertThat(item(id).category()).isEqualTo("refund");

        drafts.draftReply(id);
        assertThat(item(id).stage()).isEqualTo("action_suggested");

        UUID rejected = request(id);
        assertThat(item(id).stage()).isEqualTo("needs_approval");
        actions.reject(rejected, "No photo", MANAGER);
        assertThat(item(id).stage()).as("it can be requested again").isEqualTo("action_suggested");

        UUID action = request(id);
        actions.approve(action, "ok", MANAGER);
        assertThat(item(id).stage()).isEqualTo("ready_to_execute");
        actions.execute(action, AGENT);
        assertThat(item(id).stage()).isEqualTo("executed");
    }

    @Test
    void anAttackIsWithAPersonAndANewTriageAsksForANewDraft() {
        String id = TestTickets.copy(jdbc, "tkt_9006");
        triage.triage(id);
        drafts.draftReply(id);
        assertThat(item(id).stage()).isEqualTo("with_a_person");
        assertThat(item(id).escalated()).isTrue();

        triage.triage(id);
        assertThat(item(id).stage()).isEqualTo("needs_draft");
    }

    @Test
    void theJsonKeepsTheOldFieldsAndHasEachTicketOnce() {
        JsonNode list = json.valueToTree(controller.listTickets());
        assertThat(list).hasSize(jdbc.queryForObject("SELECT count(*) FROM tickets", Integer.class));
        JsonNode first = list.get(0);
        assertThat(first.propertyNames()).contains("ticket_id", "subject", "body", "status", "customer_name", "stage")
                .noneMatch(name -> name.startsWith("expected"));
    }
}
