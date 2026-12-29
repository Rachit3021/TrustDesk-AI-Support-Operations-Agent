package com.trustdesk.eval;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The answer key stays inside the eval package. Fails if any other package (triage, drafts, prompts, the mock AI,
 * guards, actions...) refers to the eval package, the eval tables or the eval file. A package can't use another
 * package's classes without naming it, so searching the source for the name is enough.
 */
class EvalIsolationTest {

    private static final Path MAIN = Path.of("src", "main", "java", "com", "trustdesk");

    @Test
    void noPackageOutsideEvalDependsOnTheEvalPackageOrReadsTheAnswerKey() throws IOException {
        List<Path> outside;
        try (Stream<Path> files = Files.walk(MAIN)) {
            outside = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.startsWith(MAIN.resolve("eval")))
                    .toList();
        }
        assertThat(outside).hasSizeGreaterThan(40); // the scan really looked at the code

        for (Path file : outside) {
            String code = Files.readString(file, StandardCharsets.UTF_8);
            assertThat(code).as(file.toString())
                    .doesNotContain("com.trustdesk.eval", "eval_cases", "eval_case_results", "eval_runs", "eval_cases.jsonl");
        }
    }

    @Test
    void theMockAiAndThePromptBuildersNeverMentionExpectedLabels() throws IOException {
        for (String file : List.of("ai/MockAiClient.java", "triage/TriagePromptBuilder.java",
                "draft/DraftPromptBuilder.java", "triage/PromptSections.java")) {
            String code = Files.readString(MAIN.resolve(file), StandardCharsets.UTF_8);
            assertThat(code).as(file).doesNotContain("expected", "must_cite", "answer_requirements", "allowed_actions");
        }
    }

    @Test
    void theEvalPackageCanNotCreateApproveOrRunActions() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN.resolve("eval"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                assertThat(Files.readString(file, StandardCharsets.UTF_8)).as(file.toString())
                        .doesNotContain("ToolActionService", "ToolActionRepository", "SimulatedExecutor",
                                "TriageResultRepository", "DraftRepository");
            }
        }
    }
}
