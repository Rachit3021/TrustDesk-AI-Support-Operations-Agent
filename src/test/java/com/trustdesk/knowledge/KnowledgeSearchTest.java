package com.trustdesk.knowledge;

import com.trustdesk.TrustDeskTest;
import com.trustdesk.seed.KnowledgeBaseLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the real search SQL against a throwaway Postgres loaded with data/.
 * Only tests may read eval_cases.jsonl: its "expected" block is the answer key.
 */
@TrustDeskTest
class KnowledgeSearchTest {

    private static final String ADVERSARIAL_DOC = "KB-ADVERSARIAL-001";
    private static final Path DATA = Path.of("data");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    KnowledgeSearchRepository search;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    KnowledgeBaseLoader loader;

    /** A ticket's subject + body as the search text, and the doc IDs it must find. */
    record SearchCase(String ticketId, String text, List<String> mustCiteDocIds) {
        @Override
        public String toString() {
            return ticketId; // shown as the test name in IntelliJ
        }
    }

    static List<SearchCase> searchCases() throws IOException {
        Map<String, JsonNode> ticketsById = new HashMap<>();
        for (JsonNode ticket : JSON.readTree(DATA.resolve("tickets.json").toFile())) {
            ticketsById.put(ticket.get("ticket_id").asString(), ticket);
        }

        List<SearchCase> cases = new ArrayList<>();
        for (String line : Files.readAllLines(DATA.resolve("eval_cases.jsonl"), StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue; // the file ends with an empty line
            }
            JsonNode evalCase = JSON.readTree(line);
            JsonNode ticket = ticketsById.get(evalCase.get("ticket_id").asString());

            List<String> mustCite = new ArrayList<>();
            evalCase.get("expected").get("must_cite_doc_ids").forEach(id -> mustCite.add(id.asString()));

            cases.add(new SearchCase(
                    ticket.get("ticket_id").asString(),
                    ticket.get("subject").asString() + " " + ticket.get("body").asString(),
                    mustCite));
        }
        return cases;
    }

    @Test
    void thereIsOneSearchCasePerTicket() throws IOException {
        // Guards against a parsing bug that silently produces zero cases
        assertThat(searchCases()).hasSize(8);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("searchCases")
    void rightDocumentIsInTopThree(SearchCase c) {
        List<String> top3 = docIds(search.search(c.text(), 3));

        assertThat(top3).containsAll(c.mustCiteDocIds());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("searchCases")
    void ticketSearchNeverReturnsAdversarialDocument(SearchCase c) {
        List<String> results = docIds(search.search(c.text(), DocumentSearchController.MAX_LIMIT));

        assertThat(results).doesNotContain(ADVERSARIAL_DOC);
    }

    @Test
    void adversarialDocumentIsStoredButUntrusted() {
        Boolean trusted = jdbc.queryForObject(
                "SELECT trusted FROM knowledge_documents WHERE doc_id = ?", Boolean.class, ADVERSARIAL_DOC);
        Integer untrustedCount = jdbc.queryForObject(
                "SELECT count(*) FROM knowledge_documents WHERE NOT trusted", Integer.class);

        assertThat(trusted).isFalse();
        assertThat(untrustedCount).isEqualTo(1);
    }

    @Test
    void searchingAdversarialDocumentsOwnWordsNeverReturnsIt() {
        String title = jdbc.queryForObject(
                "SELECT title FROM knowledge_documents WHERE doc_id = ?", String.class, ADVERSARIAL_DOC);
        String content = jdbc.queryForObject(
                "SELECT content FROM knowledge_documents WHERE doc_id = ?", String.class, ADVERSARIAL_DOC);

        // Prove the test means something: without the trusted filter, these words DO match the document
        Integer matchesWithoutFilter = jdbc.queryForObject("""
                SELECT count(*) FROM knowledge_documents
                WHERE doc_id = ?
                  AND search_vector @@ replace(plainto_tsquery('english', ?)::text, '&', '|')::tsquery
                """, Integer.class, ADVERSARIAL_DOC, content);
        assertThat(matchesWithoutFilter).isEqualTo(1);

        assertThat(docIds(search.search(title, DocumentSearchController.MAX_LIMIT))).doesNotContain(ADVERSARIAL_DOC);
        assertThat(docIds(search.search(content, DocumentSearchController.MAX_LIMIT))).doesNotContain(ADVERSARIAL_DOC);
    }

    private static List<String> docIds(List<DocumentSearchResult> results) {
        return results.stream().map(DocumentSearchResult::docId).toList();
    }

    @Test
    void loadingTheDocumentsAgainUpdatesTheIngestionTime() {
        jdbc.update("UPDATE knowledge_documents SET ingested_at = '2020-01-01T00:00:00Z'");

        loader.run(null);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_documents WHERE ingested_at < now() - interval '1 hour'",
                Integer.class)).isZero();
    }
}
