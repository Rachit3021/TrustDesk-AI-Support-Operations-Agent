package com.trustdesk.eval;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Loads data/eval_cases.jsonl (one JSON object per line, blank lines skipped) into eval_cases on every start.
 * This is the answer key. Only the eval package reads it, to score results after they are made;
 * it is never given to triage, drafting, the prompts or the AI.
 */
@Component
@Order(4)
public class EvalCaseLoader implements ApplicationRunner {

    private final JdbcTemplate jdbc;
    private final Path dataDir;
    private final JsonMapper json = JsonMapper.builder().build();

    public EvalCaseLoader(JdbcTemplate jdbc, @Value("${trustdesk.data-dir}") Path dataDir) {
        this.jdbc = jdbc;
        this.dataDir = dataDir;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        Path file = dataDir.resolve("eval_cases.jsonl");
        int lineNumber = 0;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                lineNumber++;
                if (line.isBlank()) {
                    continue;
                }
                JsonNode c = json.readTree(line);
                for (String field : new String[]{"case_id", "ticket_id", "input", "expected"}) {
                    if (!c.hasNonNull(field)) {
                        throw new IllegalStateException(file + " line " + lineNumber + " has no " + field);
                    }
                }
                jdbc.update("""
                        INSERT INTO eval_cases (case_id, ticket_id, input, expected) VALUES (?, ?, ?, ?::jsonb)
                        ON CONFLICT (case_id) DO UPDATE SET
                            ticket_id = EXCLUDED.ticket_id, input = EXCLUDED.input, expected = EXCLUDED.expected
                        """,
                        c.get("case_id").asString(), c.get("ticket_id").asString(), c.get("input").asString(),
                        json.writeValueAsString(c.get("expected")));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + file, e);
        }
    }
}
