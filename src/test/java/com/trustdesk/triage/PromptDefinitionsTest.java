package com.trustdesk.triage;

import com.trustdesk.draft.DraftPromptBuilder;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class PromptDefinitionsTest {

    @Test
    void everyCategoryAndPriorityHasADefinition() {
        for (Category c : Category.values()) {
            assertThat(TriagePromptBuilder.SYSTEM_PROMPT).contains("- " + c.wire() + ": ");
        }
        for (Priority p : Priority.values()) {
            assertThat(TriagePromptBuilder.SYSTEM_PROMPT).contains("- " + p.wire() + ": ");
        }
    }

    /** The definitions come from the policies. No run of 4 words from any of the 8 tickets may appear in a prompt. */
    @Test
    void promptsDontCopyWordingFromTheTickets() {
        String prompts = words(TriagePromptBuilder.SYSTEM_PROMPT + " " + DraftPromptBuilder.SYSTEM_PROMPT);
        for (JsonNode t : JsonMapper.builder().build().readTree(Path.of("data", "tickets.json").toFile())) {
            String[] ticketWords = words(t.get("subject").asString() + " " + t.get("body").asString()).split(" ");
            for (int i = 0; i + 4 <= ticketWords.length; i++) {
                String run = String.join(" ", java.util.Arrays.copyOfRange(ticketWords, i, i + 4));
                assertThat(" " + prompts + " ").as(t.get("ticket_id").asString()).doesNotContain(" " + run + " ");
            }
        }
    }

    private static String words(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip();
    }
}
