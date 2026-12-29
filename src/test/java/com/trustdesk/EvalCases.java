package com.trustdesk;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads data/eval_cases.jsonl for TESTS ONLY. The "expected" block is the answer key:
 * it is used to score results here and is never given to the app or the AI.
 */
public final class EvalCases {

    public record EvalCase(String caseId, String ticketId, JsonNode expected) {
        @Override
        public String toString() {
            return ticketId;
        }
    }

    private EvalCases() {
    }

    public static List<EvalCase> load() {
        JsonMapper json = JsonMapper.builder().build();
        List<String> lines;
        try {
            lines = Files.readAllLines(Path.of("data", "eval_cases.jsonl"), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<EvalCase> cases = new ArrayList<>();
        for (String line : lines) {
            if (line.isBlank()) {
                continue; // the file ends with an empty line
            }
            JsonNode node = json.readTree(line);
            cases.add(new EvalCase(node.get("case_id").asString(), node.get("ticket_id").asString(), node.get("expected")));
        }
        return cases;
    }
}
