package com.trustdesk.knowledge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Plain unit test: input checks happen before the database is touched, so no Spring or Docker needed. */
class DocumentSearchControllerTest {

    // The repository is never reached for invalid input, so it can be null here
    private final DocumentSearchController controller = new DocumentSearchController(null);

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\t\n"})
    void blankQueryIsBadRequest(String q) {
        assertThatThrownBy(() -> controller.search(q, 3))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void limitOutsideOneToTenIsBadRequest() {
        for (int limit : new int[]{0, -1, DocumentSearchController.MAX_LIMIT + 1}) {
            assertThatThrownBy(() -> controller.search("refund", limit))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }
}
