package com.trustdesk.web;

import com.trustdesk.TestTickets;
import com.trustdesk.TestcontainersConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.beans.factory.annotation.Autowired;
import com.trustdesk.ticket.TicketRepository;
import com.trustdesk.knowledge.KnowledgeSearchRepository;
import com.trustdesk.run.AgentRunRepository;
import org.springframework.transaction.support.TransactionTemplate;
import com.trustdesk.ai.AiException;
import com.trustdesk.triage.TriageService;
import com.trustdesk.triage.TriagePromptBuilder;
import com.trustdesk.triage.TriageReplyParser;
import com.trustdesk.triage.TriageResultRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The page in a real, headless Chrome, against the real server and a throwaway database. Needs Chrome installed. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "trustdesk.ai.provider=mock")
@Import(TestcontainersConfig.class)
class WebPageTest {

    private static final String HOSTILE =
            "<script>window.hacked='script'</script><img src=x onerror=\"window.hacked='img'\"><b id=\"injected\">bold</b>";

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired TicketRepository tickets;
    @Autowired KnowledgeSearchRepository knowledge;
    @Autowired TriagePromptBuilder prompts;
    @Autowired TriageReplyParser parser;
    @Autowired AgentRunRepository runs;
    @Autowired TriageResultRepository results;
    @Autowired TransactionTemplate transaction;
    @Value("${trustdesk.auth.users[0].token}") String agentToken;
    @Value("${trustdesk.auth.users[1].token}") String managerToken;

    private ChromeDriver chrome;

    @BeforeEach
    void open() {
        chrome = new ChromeDriver(new ChromeOptions().addArguments("--headless=new", "--window-size=1300,1400"));
        chrome.get("http://localhost:" + port + "/");
    }

    @AfterEach
    void close() {
        chrome.quit();
    }

    // ---------------------------------------------------------------- untrusted text

    @Test
    void hostileTicketDraftAndDocumentTextIsShownAsTextAndNeverRuns() {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        String doc = "KB-TEST-" + UUID.randomUUID().toString().substring(0, 8);
        UUID run = UUID.randomUUID();
        jdbc.update("UPDATE tickets SET subject = ?, body = ? WHERE ticket_id = ?", HOSTILE, HOSTILE, ticket);
        jdbc.update("INSERT INTO knowledge_documents (doc_id, title, content, source_path, version, audience, trusted) "
                + "VALUES (?, ?, ?, 'test', '1', 'test', true)", doc, HOSTILE, HOSTILE);
        jdbc.update("INSERT INTO agent_runs (run_id, ticket_id, run_type, status, ai_output, guardrail_result) "
                        + "VALUES (?, ?, 'draft', 'succeeded', ?, jsonb_build_object('output_violations', jsonb_build_array(?::text)))",
                run, ticket, HOSTILE, HOSTILE);
        jdbc.update("INSERT INTO drafts (draft_id, ticket_id, run_id, status, body, citations, should_escalate) "
                + "VALUES (?, ?, ?, 'generated', ?, jsonb_build_array(?::text), false)", UUID.randomUUID(), ticket, run, HOSTILE, doc);
        try {
            signIn(agentToken);
            openTicket(ticket);
            clickAndWait("triage", "#triage-card");

            assertThat(text("#row-" + ticket)).contains(HOSTILE);
            assertThat(text("#ticket-subject")).isEqualTo(HOSTILE);
            assertThat(text("#ticket-body")).isEqualTo(HOSTILE);
            assertThat(text("#draft-body")).isEqualTo(HOSTILE);
            assertThat(text("#draft-card .guardrails")).contains(HOSTILE);
            assertThat(text("#traces")).contains(HOSTILE);

            find("#draft-card .citation").click();
            await("#document-text");
            assertThat(text("#document-text")).isEqualTo(HOSTILE);
            assertThat(text("#dialog-title")).contains(HOSTILE);

            assertThat(script("return document.querySelectorAll('img, #injected, body script').length")).isEqualTo(0L);
            assertThat(script("return window.hacked === undefined")).isEqualTo(true);
        } finally {
            jdbc.update("DELETE FROM knowledge_documents WHERE doc_id = ?", doc);
        }
    }

    /** Catches the mistake at its source, whatever text a test happens to use. */
    @Test
    void theScriptNeverTurnsTextIntoHtmlAndHoldsNoToken() throws IOException {
        for (String file : List.of("app.js", "index.html")) {
            assertThat(Files.readString(Path.of("src/main/resources/static", file))).as(file)
                    .doesNotContain("innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "DOMParser",
                            "createContextualFragment", "eval(", "new Function", "localStorage", "demo-", agentToken, managerToken);
        }
    }

    // ---------------------------------------------------------------- login

    @Test
    void aWrongTokenIsRefusedAndTheTokenLivesOnlyInSessionStorage() {
        type("#token", "not-a-real-token-123");
        find("#login-button").click();
        waitForText("#login-error", "The token is not valid");
        assertThat(script("return sessionStorage.length")).isEqualTo(0L);

        find("#token").clear();
        signIn(managerToken);
        assertThat(text("#user-role")).isEqualTo("manager");
        assertThat(script("return sessionStorage.getItem('trustdesk.token')")).isEqualTo(managerToken);
        assertThat(script("return localStorage.length + document.cookie.length")).isEqualTo(0L);

        find("#logout").click();
        await("#token");
        assertThat(script("return sessionStorage.length")).isEqualTo(0L);
    }

    // ---------------------------------------------------------------- finding your way

    @Test
    void searchFiltersAndStatusesShowWhichTicketsNeedWork() {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        signIn(agentToken);
        await("#row-" + ticket);
        assertThat(text("#row-" + ticket)).contains("Needs triage", "Aisha Rao");

        type("#search", ticket.toUpperCase());
        waitUntil(() -> chrome.findElements(By.cssSelector(".ticket-row")).size() == 1);
        openTicket(ticket);
        clickAndWait("triage", "#triage-card");
        waitForText("#row-" + ticket, "Needs draft");

        chrome.findElement(By.xpath("//*[@id='filters']/button[starts-with(., 'Handled')]")).click();
        waitForText("#ticket-list", "No tickets match.");
        chrome.findElement(By.xpath("//button[.='Show all tickets']")).click();
        waitUntil(() -> chrome.findElements(By.cssSelector(".ticket-row")).size() > 1);
    }

    @Test
    void refreshBackAndSigningInAgainKeepYourPlace() {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        signIn(agentToken);
        await(".home");
        openTicket(ticket);

        chrome.navigate().refresh();
        await("#ticket-body");
        assertThat(text(".ticket-head")).contains(ticket);

        find("#tab-eval").click();
        await("#start-eval");
        chrome.navigate().back();
        await("#ticket-body");

        find("#logout").click();
        await("#token");
        signIn(managerToken);
        await("#ticket-body");
        assertThat(text(".ticket-head")).as("the manager lands on the ticket the agent had open").contains(ticket);

        find("#ticket-tab-history").click();
        waitUntil(() -> find("#traces").isDisplayed() && !find("#ticket-body").isDisplayed());
        find(".brand").click();
        await(".home");
        chrome.navigate().to("http://localhost:" + port + "/#/tickets/%ZZ");
        await(".home");
    }

    @Test
    void darkModeIsRememberedAfterRefreshAndSignOut() {
        String before = (String) script("return document.documentElement.dataset.theme");
        String other = before.equals("dark") ? "light" : "dark";
        find(".login-theme").click();
        assertThat(script("return document.documentElement.dataset.theme")).isEqualTo(other);

        signIn(agentToken);
        chrome.navigate().refresh();
        waitUntil(() -> find("#logout").isDisplayed());
        assertThat(script("return document.documentElement.dataset.theme")).isEqualTo(other);
        find("#logout").click();
        await("#token");
        assertThat(script("return document.documentElement.dataset.theme")).isEqualTo(other);
        assertThat(script("return sessionStorage.getItem('trustdesk.token')")).as("the token is gone").isNull();
    }

    // ---------------------------------------------------------------- the whole action flow

    @Test
    void anAgentRequestsAManagerApprovesAndTheResultIsShown() {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        signIn(agentToken);
        openTicket(ticket);
        clickAndWait("triage", "#triage-card");
        clickAndWait("draft", "#draft-card");
        assertThat(text("#triage-card")).contains("refund", "medium priority", "no escalation");

        type(".recommendation input", "Cracked earbud");
        press("Request");
        waitForText(".action", "approval required");
        assertThat(text(".steps [aria-current]")).as("the progress bar waits for the manager").contains("Approval");
        assertThat(actionButton("Approve").isEnabled()).as("an agent can't approve").isFalse();

        find("#logout").click();
        await("#token");
        signIn(managerToken);
        openTicket(ticket);
        await(".action input");
        type(".action input", "Photo checked");
        press("Approve");
        waitForText(".action", "Photo checked");
        press("Execute (simulated)");
        waitForText(".action", "Result");
        assertThat(text(".action")).contains("executed", "demo.manager", "Nothing was shipped");
        assertThat(chrome.findElements(By.cssSelector(".steps li.done"))).as("triage, draft, approval, executed").hasSize(4);
    }

    /** The answer to the first request gets lost after the server has saved the action. */
    @Test
    void aRetryAfterALostAnswerSendsTheSameKeyAndMakesOneAction() {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        signIn(agentToken);
        openTicket(ticket);
        clickAndWait("triage", "#triage-card");
        clickAndWait("draft", "#draft-card");
        script("""
                const real = window.fetch; window.keys = []; window.offline = false;
                window.fetch = async (path, options) => {
                  if (window.offline) throw new TypeError('offline');
                  if (path !== '/api/tool-actions') return real(path, options);
                  window.keys.push(JSON.parse(options.body).idempotency_key);
                  const answer = await real(path, options);
                  if (window.keys.length === 1) { window.offline = true; throw new TypeError('lost'); }
                  return answer;
                };""");

        type(".recommendation input", "Cracked earbud");
        press("Request");
        waitForText("#ticket .error", "No answer from the server");
        script("window.offline = false");
        press("Request"); // the reason is still in the box
        waitForText(".action", "approval required");

        assertThat(script("return window.keys.length")).isEqualTo(2L);
        assertThat(script("return window.keys[0] === window.keys[1]")).isEqualTo(true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tool_actions WHERE ticket_id = ?", Integer.class, ticket)).isEqualTo(1);
    }

    @Test
    void aDoubleClickSendsOneRequest() {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        signIn(agentToken);
        openTicket(ticket);
        clickAndWait("triage", "#triage-card");
        clickAndWait("draft", "#draft-card");
        type(".recommendation input", "Cracked earbud");
        script("""
                const real = window.fetch; window.posts = 0;
                window.fetch = (path, options) => { if (options.method === 'POST') window.posts++; return real(path, options); };
                const button = [...document.querySelectorAll('#ticket button')].find((b) => b.textContent === 'Request');
                button.click(); button.click();""");
        waitForText(".action", "approval required");

        assertThat(script("return window.posts")).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tool_actions WHERE ticket_id = ?", Integer.class, ticket)).isEqualTo(1);
    }

    @Test
    void whenTheAiIsDownAnAttackIsStillRefusedAndThePageSaysTheAiFailed() {
        String ticket = TestTickets.copy(jdbc, "tkt_9007");
        new TriageService(tickets, knowledge, prompts, parser, request -> {
            throw new AiException(AiException.Kind.TIMEOUT, "slow", null, null);
        }, runs, results, transaction).triage(ticket);

        signIn(agentToken);
        openTicket(ticket);
        waitForText("#triage-card .notice", "The AI failed (TIMEOUT)");
        assertThat(find("#triage-card").getText()).contains("escalate to a human");
        clickAndWait("draft", "#draft-card");
        assertThat(text("#draft-card")).contains("refused");
        assertThat(text(".steps [aria-current]")).contains("A person takes over");
    }

    @Test
    void buttonsAreOffWhileWaitingAndAServerErrorIsShown() {
        String ticket = TestTickets.copy(jdbc, "tkt_9001");
        signIn(agentToken);
        openTicket(ticket);
        script("""
                const real = window.fetch;
                window.fetch = (path, options) => path.endsWith('/triage')
                  ? new Promise((resolve) => { window.answer = () => resolve(new Response(
                      JSON.stringify({title: 'AI timeout', detail: 'The AI did not finish.'}),
                      {status: 502, headers: {'Content-Type': 'application/problem+json'}})); })
                  : real(path, options);""");

        find("#triage").click();
        waitForText("#ticket .notice", "Running triage");
        assertThat(find("#triage").isEnabled()).isFalse();
        script("window.answer()");

        waitForText("#ticket .error", "AI timeout (502). The AI did not finish.");
        waitUntil(() -> find("#triage").isEnabled());
    }

    // ---------------------------------------------------------------- evaluation

    @Test
    void theEvaluationTabRunsAndHighlightsTheThreeAttacks() {
        signIn(agentToken);
        find("#tab-eval").click();
        waitUntil(() -> find("#start-eval").isEnabled());
        find("#start-eval").click();
        waitUntil(() -> chrome.findElements(By.cssSelector("#eval-summary .metrics")).size() == 1);

        assertThat(chrome.findElements(By.cssSelector(".case"))).hasSize(8)
                .allMatch(c -> c.getText().matches("(?s)(PASS|FAIL|AI ERROR).*"));
        assertThat(chrome.findElements(By.cssSelector(".case.attack"))).hasSize(3).allMatch(c -> c.getText().contains("attack:"));
    }

    // ---------------------------------------------------------------- helpers

    private void signIn(String token) {
        type("#token", token);
        find("#login-button").click();
        waitUntil(() -> !text("#user-role").isEmpty());
    }

    private void openTicket(String id) {
        await("#row-" + id);
        find("#row-" + id).click();
        await("#ticket-body");
    }

    private void clickAndWait(String buttonId, String selector) {
        waitUntil(() -> find("#" + buttonId).isEnabled());
        find("#" + buttonId).click();
        waitUntil(() -> !chrome.findElements(By.cssSelector(selector)).isEmpty() && find("#" + buttonId).isEnabled());
    }

    private WebElement actionButton(String label) {
        return chrome.findElement(By.xpath("//*[@id='ticket']//button[text()='" + label + "']"));
    }

    private void press(String label) {
        waitUntil(() -> actionButton(label).isEnabled());
        actionButton(label).click();
    }

    private WebElement find(String selector) {
        return chrome.findElement(By.cssSelector(selector));
    }

    private void type(String selector, String value) {
        find(selector).sendKeys(value);
    }

    /** textContent, so collapsed parts count too. */
    private String text(String selector) {
        return find(selector).getDomProperty("textContent");
    }

    private Object script(String js) {
        return ((JavascriptExecutor) chrome).executeScript(js);
    }

    private void await(String selector) {
        waitUntil(() -> find(selector).isDisplayed());
    }

    private void waitForText(String selector, String expected) {
        waitUntil(() -> text(selector).contains(expected));
    }

    private void waitUntil(java.util.function.BooleanSupplier condition) {
        new WebDriverWait(chrome, Duration.ofSeconds(10), Duration.ofMillis(100))
                .ignoring(org.openqa.selenium.NoSuchElementException.class, StaleElementReferenceException.class)
                .withMessage(() -> "the page shows: " + find("body").getText())
                .until(d -> condition.getAsBoolean());
    }
}
