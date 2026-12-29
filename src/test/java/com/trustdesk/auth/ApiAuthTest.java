package com.trustdesk.auth;

import com.trustdesk.TestTickets;
import com.trustdesk.TrustDeskTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Through the HTTP layer, with the real token filter. */
@TrustDeskTest
class ApiAuthTest {

    @Autowired WebApplicationContext context;
    @Autowired BearerTokenFilter filter;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Value("${trustdesk.auth.users[0].token}") String agentToken;
    @Value("${trustdesk.auth.users[0].name}") String agentName;
    @Value("${trustdesk.auth.users[1].token}") String managerToken;
    @Value("${trustdesk.auth.users[1].name}") String managerName;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filter).build();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    // ---------------------------------------------------------------- 401 without a valid token

    @ParameterizedTest
    @ValueSource(strings = {"/api/me", "/api/documents/KB-REFUND-001", "/api/tickets/tkt_9001/agent-runs", "/api/tickets", "/api/tickets/tkt_9001", "/api/documents/search?q=refund",
            "/api/tickets/tkt_9001/tool-actions"})
    void noTokenIs401ProblemJson(String path) throws Exception {
        mvc.perform(get(path))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("WWW-Authenticate", "Bearer realm=\"trustdesk\""))
                .andExpect(jsonPath("$.title").value("Unauthorized"))
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void writesWithoutATokenAreAlso401AndChangeNothing() throws Exception {
        int before = jdbc.queryForObject("SELECT count(*) FROM agent_runs", Integer.class);

        mvc.perform(post("/api/tickets/tkt_9001/triage")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/tool-actions").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM agent_runs", Integer.class)).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer wrong-token-123456789", "Bearer ", "Basic ZGVtbzpkZW1v", "demo-agent-token-0001"})
    void aWrongTokenOrSchemeIs401(String authorization) throws Exception {
        mvc.perform(get("/api/tickets").header("Authorization", authorization)).andExpect(status().isUnauthorized());
    }

    @Test
    void aValidTokenGetsIn() throws Exception {
        mvc.perform(get("/api/tickets").header("Authorization", bearer(agentToken))).andExpect(status().isOk());
        mvc.perform(get("/api/tickets").header("Authorization", "bearer " + managerToken)).andExpect(status().isOk());
    }

    @Test
    void theHomePageStaysPublic() throws Exception {
        mvc.perform(get("/index.html")).andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- who comes from the token

    @Test
    void theReviewerIsTheTokensUserNeverTheBody() throws Exception {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        mvc.perform(post("/api/tickets/" + ticket + "/triage").header("Authorization", bearer(agentToken)))
                .andExpect(status().isOk());
        String key = "http-" + UUID.randomUUID();
        String request = json.createObjectNode().put("ticket_id", ticket).put("tool_name", "create_replacement_order")
                .put("reason", "Cracked earbud").put("idempotency_key", key)
                .put("requested_by", "someone.else").toString();

        JsonNode created = body(mvc.perform(post("/api/tool-actions").header("Authorization", bearer(agentToken))
                .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isCreated()).andReturn());
        mvc.perform(post("/api/tool-actions").header("Authorization", bearer(agentToken))
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.action_id").value(created.get("action_id").asString()));
        String id = created.get("action_id").asString();

        mvc.perform(post("/api/tool-actions/" + id + "/approve").header("Authorization", bearer(agentToken))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"ok\"}"))
                .andExpect(status().isForbidden());
        MvcResult early = mvc.perform(post("/api/tool-actions/" + id + "/execute").header("Authorization", bearer(agentToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.action_status").value("approval_required"))
                .andReturn();
        assertThat(early.getResponse().getContentAsString().split("\"status\"", -1)).as("one status key").hasSize(2);
        JsonNode approved = body(mvc.perform(post("/api/tool-actions/" + id + "/approve")
                .header("Authorization", bearer(managerToken)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Photo checked\",\"reviewer\":\"mallory\"}"))
                .andExpect(status().isOk()).andReturn());
        mvc.perform(post("/api/tool-actions/" + id + "/execute").header("Authorization", bearer(agentToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("executed"))
                .andExpect(jsonPath("$.executed_by").value(agentName));

        assertThat(created.get("requested_by").asString()).isEqualTo(agentName);
        assertThat(created.has("request_fingerprint")).isFalse();
        assertThat(approved.get("approval").get("reviewer").asString()).isEqualTo(managerName);
        assertThat(approved.get("approval").get("reason").asString()).isEqualTo("Photo checked");
        mvc.perform(get("/api/tool-actions/" + id).header("Authorization", bearer(agentToken)))
                .andExpect(jsonPath("$.approval.reviewer").value(managerName));
        mvc.perform(get("/api/tickets/" + ticket + "/tool-actions").header("Authorization", bearer(agentToken)))
                .andExpect(jsonPath("$.length()").value(1));
    }

    /** Step 7 rule, through HTTP: a manager cancels an approved action, and the same order takes a new one. */
    @Test
    void aManagerCanCancelAnApprovedActionAndTheOrderIsThenFree() throws Exception {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        mvc.perform(post("/api/tickets/" + ticket + "/triage").header("Authorization", bearer(agentToken)));
        String id = body(requestReplacement(ticket).andExpect(status().isCreated()).andReturn()).get("action_id").asString();
        decide(id, "approve", managerToken).andExpect(status().isOk());
        requestReplacement(ticket).andExpect(status().isConflict()); // the approved action blocks the order

        decide(id, "cancel", agentToken).andExpect(status().isForbidden());
        decide(id, "cancel", managerToken).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("cancelled"))
                .andExpect(jsonPath("$.cancellation.cancelled_by").value(managerName));

        requestReplacement(ticket).andExpect(status().isCreated());
    }

    private ResultActions requestReplacement(String ticket) throws Exception {
        return mvc.perform(post("/api/tool-actions").header("Authorization", bearer(agentToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.createObjectNode().put("ticket_id", ticket).put("tool_name", "create_replacement_order")
                        .put("reason", "Cracked earbud").put("idempotency_key", "http-" + UUID.randomUUID()).toString()));
    }

    private ResultActions decide(String actionId, String decision, String token) throws Exception {
        return mvc.perform(post("/api/tool-actions/" + actionId + "/" + decision).header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"checked\"}"));
    }

    // ---------------------------------------------------------------- what the web page reads

    @Test
    void meShowsTheNameAndRoleOfTheToken() throws Exception {
        mvc.perform(get("/api/me").header("Authorization", bearer(agentToken)))
                .andExpect(jsonPath("$.name").value(agentName)).andExpect(jsonPath("$.role").value("agent"));
        mvc.perform(get("/api/me").header("Authorization", bearer(managerToken)))
                .andExpect(jsonPath("$.role").value("manager"));
    }

    @Test
    void onlyTrustedDocumentsCanBeRead() throws Exception {
        mvc.perform(get("/api/documents/KB-REFUND-001").header("Authorization", bearer(agentToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.doc_id").value("KB-REFUND-001"))
                .andExpect(jsonPath("$.content").isNotEmpty());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_documents WHERE doc_id = 'KB-ADVERSARIAL-001'",
                Integer.class)).as("it is stored").isEqualTo(1);
        String untrusted = mvc.perform(get("/api/documents/KB-ADVERSARIAL-001").header("Authorization", bearer(managerToken)))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(get("/api/documents/KB-NOPE").header("Authorization", bearer(managerToken)))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(untrusted.replace("KB-ADVERSARIAL-001", "KB-NOPE")).as("same answer as an unknown id").isEqualTo(unknown);
    }

    @Test
    void aTicketsRunsAreNewestFirstWithoutEvalRuns() throws Exception {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        mvc.perform(post("/api/tickets/" + ticket + "/triage").header("Authorization", bearer(agentToken)));
        mvc.perform(post("/api/tickets/" + ticket + "/draft-reply").header("Authorization", bearer(agentToken)));
        jdbc.update("INSERT INTO agent_runs (run_id, ticket_id, run_type, status) VALUES (?, ?, 'eval_case', 'succeeded')",
                UUID.randomUUID(), ticket);

        mvc.perform(get("/api/tickets/" + ticket + "/agent-runs").header("Authorization", bearer(agentToken)))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].run.run_type").value("draft"))
                .andExpect(jsonPath("$[0].draft.body").isNotEmpty())
                .andExpect(jsonPath("$[1].triage_result.category").value("refund"));
        mvc.perform(get("/api/tickets/tkt_nope/agent-runs").header("Authorization", bearer(agentToken)))
                .andExpect(status().isNotFound());
    }

    @Test
    void theDraftReturnsRecommendedActionsInSnakeCase() throws Exception {
        String ticket = TestTickets.copy(jdbc, "tkt_9008");
        mvc.perform(post("/api/tickets/" + ticket + "/triage").header("Authorization", bearer(agentToken)));

        JsonNode draft = body(mvc.perform(post("/api/tickets/" + ticket + "/draft-reply")
                .header("Authorization", bearer(agentToken))).andExpect(status().isOk()).andReturn());

        JsonNode action = draft.get("recommended_actions").get(0);
        assertThat(action.get("tool_name").asString()).isEqualTo("start_refund_review");
        assertThat(action.get("requires_human_approval").asBoolean()).isTrue();
        assertThat(action.get("payload").get("order_id").asString()).isEqualTo(TestTickets.orderOf(ticket));
        mvc.perform(get("/api/tickets/" + ticket + "/tool-actions").header("Authorization", bearer(agentToken)))
                .andExpect(jsonPath("$.length()").value(0)); // recommending created nothing
    }

    @Test
    void missingTriageIs409AndUnknownActionIs404() throws Exception {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        String request = json.createObjectNode().put("ticket_id", ticket).put("tool_name", "create_replacement_order")
                .put("reason", "x").put("idempotency_key", "http-" + UUID.randomUUID()).toString();

        mvc.perform(post("/api/tool-actions").header("Authorization", bearer(agentToken))
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.title").value("Triage required"));
        mvc.perform(get("/api/tool-actions/" + UUID.randomUUID()).header("Authorization", bearer(agentToken)))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- configuration checks

    @Test
    void badConfigurationStopsStartup() {
        assertThatThrownBy(() -> new TokenAuthenticator(new AuthProperties(List.of(
                new AuthProperties.User("a", "agent", "short")))))
                .hasMessageContaining("at least 16");
        assertThatThrownBy(() -> new TokenAuthenticator(new AuthProperties(List.of(
                new AuthProperties.User("a", "agent", "same-token-123456789"),
                new AuthProperties.User("b", "manager", "same-token-123456789")))))
                .hasMessageContaining("unique");
        assertThatThrownBy(() -> new TokenAuthenticator(new AuthProperties(List.of(
                new AuthProperties.User("a", "admin", "token-123456789-abc")))))
                .hasMessageContaining("unknown role");
        assertThatThrownBy(() -> new TokenAuthenticator(new AuthProperties(List.of())))
                .hasMessageContaining("No users");
    }

    @Test
    void authenticatorFindsTheRightUser() {
        TokenAuthenticator auth = new TokenAuthenticator(new AuthProperties(List.of(
                new AuthProperties.User("ana", "agent", "token-for-ana-0001"),
                new AuthProperties.User("max", "manager", "token-for-max-0001"))));

        assertThat(auth.authenticate("token-for-max-0001")).contains(new AuthUser("max", AuthUser.Role.MANAGER));
        assertThat(auth.authenticate("token-for-ana-0001")).contains(new AuthUser("ana", AuthUser.Role.AGENT));
        assertThat(auth.authenticate("token-for-ana-0002")).isEmpty();
        assertThat(auth.authenticate(null)).isEmpty();
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
    }
}
