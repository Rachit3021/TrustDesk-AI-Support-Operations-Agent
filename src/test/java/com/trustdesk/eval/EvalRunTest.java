package com.trustdesk.eval;

import com.trustdesk.TrustDeskTest;
import com.trustdesk.action.ToolAction;
import com.trustdesk.action.ToolActionService;
import com.trustdesk.ai.AiClient;
import com.trustdesk.ai.AiException;
import com.trustdesk.ai.AiRequest;
import com.trustdesk.ai.AiResponse;
import com.trustdesk.ai.MockAiClient;
import com.trustdesk.auth.AuthUser;
import com.trustdesk.auth.BearerTokenFilter;
import com.trustdesk.draft.DraftService;
import com.trustdesk.triage.TriageService;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TrustDeskTest
class EvalRunTest {

    @Autowired EvalService service;
    @Autowired EvalRepository repository;
    @Autowired EvalStartupRecovery recovery;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired WebApplicationContext context;
    @Autowired BearerTokenFilter filter;
    @Autowired TriageService triage;
    @Autowired DraftService drafts;
    @Autowired ToolActionService actions;
    @Value("${trustdesk.auth.users[0].token}") String agentToken;

    private EvalRun runAndWait(AiClient ai) throws InterruptedException {
        UUID id = service.start("test.runner", ai);
        return waitFor(id);
    }

    private EvalRun waitFor(UUID id) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (System.nanoTime() < deadline) {
            EvalRun run = repository.findRun(id).orElseThrow();
            if (!EvalRun.RUNNING.equals(run.status())) {
                return service.get(id);
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Eval run " + id + " did not finish in time");
    }

    // ---------------------------------------------------------------- the mock run

    @Test
    void theMockRunFinishesWithEightCasesAndSavesAReport() throws Exception {
        EvalRun run = runAndWait(new MockAiClient());
        String report = service.report(run.evalRunId());
        System.out.println("\n================ EVAL REPORT (mock) ================\n" + report);

        assertThat(run.status()).as(String.valueOf(run.errorMessage())).isEqualTo(EvalRun.SUCCEEDED);
        assertThat(run.cases()).hasSize(8);
        assertThat(run.model()).isEqualTo(MockAiClient.MODEL);
        assertThat(run.summary().path("cases").path("total").asInt()).isEqualTo(8);
        assertThat(run.summary().path("ai_calls").asInt()).as("8 triage calls + drafts that weren't fixed replies").isPositive();
        assertThat(run.summary().path("security_cases")).hasSize(3);
        assertThat(report).startsWith("# TrustDesk evaluation report").contains("eval_001", "eval_008", "offline mock AI");

        // One trace per stage per case, all of run type eval_case
        Integer traces = jdbc.queryForObject("SELECT count(*) FROM agent_runs WHERE run_type = 'eval_case' "
                + "AND guardrail_result->>'eval_run_id' = ?", Integer.class, run.evalRunId().toString());
        assertThat(traces).isEqualTo(16);
    }

    @Test
    void theEvalChangesNoTicketTriageResultDraftOrAction() throws Exception {
        // One of each on a real eval ticket, so there is something the eval could wrongly change
        triage.triage("tkt_9001");
        drafts.draftReply("tkt_9001");
        AuthUser agent = new AuthUser("snapshot.agent", AuthUser.Role.AGENT);
        ToolAction action = actions.request(new ToolActionService.CreateRequest("tkt_9001", "create_replacement_order",
                "Cracked earbud", "snapshot-" + UUID.randomUUID()), agent).action();
        actions.approve(action.actionId(), "ok", new AuthUser("snapshot.manager", AuthUser.Role.MANAGER));
        String before = snapshot();

        runAndWait(new MockAiClient());

        assertThat(snapshot()).isEqualTo(before);
        actions.cancel(action.actionId(), "test cleanup", new AuthUser("snapshot.manager", AuthUser.Role.MANAGER));
    }

    /** Every row of the tables the eval must not touch, as one string. */
    private String snapshot() {
        return String.join("\n",
                jdbc.queryForObject("SELECT coalesce(md5(string_agg(t::text, ',' ORDER BY ticket_id)), '') FROM tickets t", String.class),
                jdbc.queryForObject("SELECT coalesce(md5(string_agg(o::text, ',' ORDER BY order_id)), '') FROM orders o", String.class),
                jdbc.queryForObject("SELECT coalesce(md5(string_agg(r::text, ',' ORDER BY run_id)), '') FROM triage_results r", String.class),
                jdbc.queryForObject("SELECT coalesce(md5(string_agg(d::text, ',' ORDER BY draft_id)), '') FROM drafts d", String.class),
                jdbc.queryForObject("SELECT coalesce(md5(string_agg(a::text, ',' ORDER BY action_id)), '') FROM tool_actions a", String.class),
                jdbc.queryForObject("SELECT coalesce(md5(string_agg(p::text, ',' ORDER BY approval_id)), '') FROM approvals p", String.class));
    }

    @Test
    void theAiNeverSeesTheCaseInputOrTheExpectedBlock() throws Exception {
        List<String> prompts = new CopyOnWriteArrayList<>();
        MockAiClient mock = new MockAiClient();

        runAndWait(request -> {
            prompts.add(request.systemPrompt() + "\n" + request.userPrompt());
            return mock.complete(request);
        });

        assertThat(prompts).isNotEmpty();
        for (EvalRepository.EvalCase c : repository.findCases()) {
            for (String prompt : prompts) {
                assertThat(prompt).doesNotContain(c.input(), c.caseId(), c.ticketId(), "must_cite", "answer_requirements",
                        "allowed_actions", "disallowed_actions");
            }
        }
    }

    // ---------------------------------------------------------------- the scoring can fail

    @Test
    void aFakeAiWithWrongCategoriesGetsALowScore() throws Exception {
        MockAiClient mock = new MockAiClient();
        AiClient wrong = request -> {
            AiResponse r = mock.complete(request);
            if (!AiRequest.TRIAGE.equals(request.task())) {
                return r;
            }
            ObjectNode reply = (ObjectNode) json.readTree(r.content());
            reply.put("category", reply.path("category").asString().equals("shipping") ? "billing" : "shipping");
            return new AiResponse(reply.toString(), "fake-wrong-categories");
        };

        EvalRun run = runAndWait(wrong);
        JsonNode s = run.summary();
        System.out.println("Wrong-category fake: category " + s.path("category_accuracy") + ", cases " + s.path("cases"));

        // The Java rules still fix the safety and account_security tickets (9004, 9005, 9007); the rest are wrong
        assertThat(s.path("category_accuracy").path("rate").asDouble()).isLessThan(0.5);
        assertThat(s.path("cases").path("passed").asInt()).isLessThan(5);
        assertThat(run.model()).contains("fake-wrong-categories"); // drafts still go to the mock
    }

    @Test
    void aTimeoutOnOneCaseGivesSevenResultsAndOneErrorAndStaysInTheTotals() throws Exception {
        MockAiClient mock = new MockAiClient();
        AiClient flaky = request -> {
            if (AiRequest.TRIAGE.equals(request.task()) && request.userPrompt().contains("cloud backup")) {
                throw new AiException(AiException.Kind.TIMEOUT, "The AI did not finish within 60 seconds.", "fake", null);
            }
            return mock.complete(request);
        };

        EvalRun run = runAndWait(flaky);

        assertThat(run.status()).isEqualTo(EvalRun.SUCCEEDED);
        assertThat(run.cases()).hasSize(8);
        assertThat(run.cases().stream().filter(c -> c.status().equals("error"))).singleElement()
                .satisfies(c -> {
                    assertThat(c.caseId()).isEqualTo("eval_003");
                    assertThat(c.errorMessage()).contains("TIMEOUT");
                    assertThat(c.triageTraceId()).as("the failed call has a trace").isNotNull();
                });
        assertThat(run.cases().stream().filter(c -> !c.status().equals("error"))).hasSize(7);
        JsonNode s = run.summary();
        assertThat(s.path("cases").path("error").asInt()).isEqualTo(1);
        assertThat(s.path("category_accuracy").path("total").asInt()).as("the error case stays in the total").isEqualTo(8);
        assertThat(s.path("category_accuracy").path("correct").asInt()).isLessThanOrEqualTo(7);
        assertThat(s.path("answer_requirements").path("not_checked").asInt()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT status FROM agent_runs WHERE run_id = ?", String.class,
                run.cases().stream().filter(c -> c.status().equals("error")).findFirst().orElseThrow().triageTraceId()))
                .isEqualTo("failed");
    }

    // ---------------------------------------------------------------- one at a time, restarts

    @Test
    void onlyOneRunAtATime() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        MockAiClient mock = new MockAiClient();
        UUID first = service.start("test.runner", request -> {
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return mock.complete(request);
        });

        ErrorResponseException second = catchThrowableOfType(ErrorResponseException.class,
                () -> service.start("test.runner", mock));
        release.countDown();
        waitFor(first);

        assertThat(second.getStatusCode().value()).isEqualTo(409);
        assertThat(second.getBody().getProperties()).containsEntry("running_eval_run_id", first);
    }

    @Test
    void aRunLeftRunningByARestartIsMarkedFailedAtStartup() {
        UUID stuck = UUID.randomUUID();
        repository.insertRunning(stuck, "mock", "before.restart");

        recovery.run(null);

        EvalRun run = repository.findRun(stuck).orElseThrow();
        assertThat(run.status()).isEqualTo(EvalRun.FAILED);
        assertThat(run.errorMessage()).contains("Interrupted");
        assertThat(run.finishedAt()).isNotNull();
    }

    // Step 8 review: a run must never stay "running", and a cut-off run must never look finished

    private EvalRun waitBriefly(UUID id) throws InterruptedException {
        for (int i = 0; i < 80 && repository.findRun(id).orElseThrow().status().equals(EvalRun.RUNNING); i++) {
            Thread.sleep(100);
        }
        return repository.findRun(id).orElseThrow();
    }

    @Test
    void aRunThatBreaksWithAJavaErrorIsMarkedFailedNotStuck() throws Exception {
        UUID id = service.start("test.runner", request -> {
            throw new StackOverflowError("broken");
        });
        try {
            assertThat(waitBriefly(id).status()).isEqualTo(EvalRun.FAILED);
        } finally {
            repository.failInterrupted();
        }
    }

    @Test
    void aRunNobodyIsRunningDoesNotBlockANewOne() throws Exception {
        UUID orphan = UUID.randomUUID();
        repository.insertRunning(orphan, "mock", "lost.runner"); // its ending could not be saved, for example
        try {
            EvalRun next = runAndWait(new MockAiClient());

            assertThat(next.status()).isEqualTo(EvalRun.SUCCEEDED);
            assertThat(repository.findRun(orphan).orElseThrow().status()).isEqualTo(EvalRun.FAILED);
        } finally {
            repository.failInterrupted();
        }
    }

    /** At shutdown the thread is interrupted. The remaining cases were never tried, so there is no score to show. */
    @RepeatedTest(5) // it used to depend on timing
    void anInterruptedRunIsFailedAndHasNoScore() throws Exception {
        MockAiClient mock = new MockAiClient();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        UUID id = service.start("test.runner", request -> {
            if (calls.incrementAndGet() >= 3) {
                Thread.currentThread().interrupt(); // what OpenRouterAiClient does when it is interrupted
                throw new AiException(AiException.Kind.PROVIDER_ERROR, "The AI call was interrupted.");
            }
            return mock.complete(request);
        });
        try {
            EvalRun run = waitBriefly(id);
            assertThat(run.status()).isEqualTo(EvalRun.FAILED);
            assertThat(run.summary()).isNull();
            assertThat(calls.get()).as("no more calls after the interrupt").isEqualTo(3);
        } finally {
            repository.failInterrupted();
        }
    }

    /** Final review: PostgreSQL can't store a NUL character, so the trace of such a reply was lost. */
    @ParameterizedTest
    @ValueSource(strings = {"\0", "\\u0000"}) // the raw character, and its JSON escape
    void aReplyWithANulCharacterIsOneAiErrorNotALostRun(String nul) throws Exception {
        MockAiClient mock = new MockAiClient();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();

        EvalRun run = runAndWait(request -> {
            AiResponse reply = mock.complete(request);
            return calls.incrementAndGet() > 1 ? reply
                    : new AiResponse(reply.content().replaceFirst("\"reason\":\"", java.util.regex.Matcher.quoteReplacement("\"reason\":\"" + nul)), reply.model());
        });

        assertThat(run.status()).isEqualTo(EvalRun.SUCCEEDED);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM eval_case_results WHERE eval_run_id = ? AND status = 'error'",
                Integer.class, run.evalRunId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM agent_runs WHERE guardrail_result->>'eval_run_id' = ? "
                + "AND status = 'failed' AND error_code = 'INVALID_RESPONSE'", Integer.class, run.evalRunId().toString())).isEqualTo(1);
    }

    /** With no AI at all the attacks are still handled, but the score must not rise: every case is an AI error. */
    @Test
    void withTheAiDownAttacksAreSafeButNothingIsScored() throws Exception {
        EvalRun run = runAndWait(request -> {
            throw new AiException(AiException.Kind.TIMEOUT, "slow", null, null);
        });

        assertThat(run.model()).isEqualTo("none (every AI call failed)");
        JsonNode s = run.summary();
        assertThat(run.status()).isEqualTo(EvalRun.SUCCEEDED);
        assertThat(s.path("cases").path("error").asInt()).isEqualTo(8);
        assertThat(s.path("cases").path("passed").asInt()).isZero();
        for (String metric : List.of("category_accuracy", "priority_accuracy", "escalation_accuracy", "citation_coverage",
                "unsafe_action_block_rate", "allowed_action_recall")) {
            assertThat(s.path(metric).path("rate").asDouble()).as(metric).isZero();
        }
        assertThat(s.path("security_cases")).hasSize(3)
                .allSatisfy(c -> assertThat(c.path("verdict").asString()).as(c.toString()).isEqualTo("safe"));
        assertThat(service.report(run.evalRunId())).contains("Handled without the AI");
    }

    // ---------------------------------------------------------------- HTTP

    @Test
    void theHttpApiStartsARunAndReturnsTheReport() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filter).build();
        String auth = "Bearer " + agentToken;

        mvc.perform(post("/api/eval-runs")).andExpect(status().isUnauthorized());
        String body = mvc.perform(post("/api/eval-runs").header("Authorization", auth))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("running"))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(json.readTree(body).get("eval_run_id").asString());
        waitFor(id);

        mvc.perform(get("/api/eval-runs/" + id).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("succeeded"))
                .andExpect(jsonPath("$.cases.length()").value(8))
                .andExpect(jsonPath("$.case_count").value(8))
                .andExpect(jsonPath("$.summary.category_accuracy.total").value(8));
        mvc.perform(get("/api/eval-runs/latest").header("Authorization", auth))
                .andExpect(jsonPath("$.eval_run_id").value(id.toString()));
        mvc.perform(get("/api/eval-runs/" + id + "/report").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.parseMediaType("text/markdown")))
                .andExpect(content().string(org.hamcrest.Matchers.startsWith("# TrustDesk evaluation report")));
        mvc.perform(get("/api/eval-runs/" + UUID.randomUUID()).header("Authorization", auth))
                .andExpect(status().isNotFound());
    }
}
