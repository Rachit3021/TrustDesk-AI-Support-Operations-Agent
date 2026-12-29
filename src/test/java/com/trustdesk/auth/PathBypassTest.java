package com.trustdesk.auth;

import com.trustdesk.TestcontainersConfig;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Against the real Tomcat, not MockMvc: Tomcat decodes %61 to "a", drops ";x" and merges "//" before it picks a
 * controller, so a filter that looks at the raw path can be fooled. Every path is private unless it is on the
 * exact public list.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "trustdesk.ai.provider=mock")
@Import(TestcontainersConfig.class)
class PathBypassTest {

    @LocalServerPort int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> get(String rawPath) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + rawPath)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/tickets", "/%61pi/tickets", "/api;x/tickets", "//api/tickets", "/api/tickets;x",
            "/%2561pi/tickets", "/API/tickets", "/api/tickets/", "/api/./tickets", "/x/../api/tickets",
            "/api/tickets/tkt_9001", "/api;/tickets/tkt_9001", "/%61%70%69/tickets/tkt_9001",
            "/index.html/../api/tickets", "/;x/api/tickets",
    })
    void noPathReturnsDataWithoutAToken(String path) throws Exception {
        HttpResponse<String> response = get(path);

        assertThat(response.statusCode()).as(path).isNotEqualTo(200);
        assertThat(response.body()).as(path).doesNotContain("tkt_9001", "aisha", "ord_5001");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/app.js/", "/%61pp.js", "/app.js;x", "/unknown", "/actuator", "/error", "/static/index.html"})
    void pathsOffThePublicListNeedAToken(String path) throws Exception {
        assertThat(get(path).statusCode()).as(path).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/index.html", "/app.css", "/app.js"})
    void thePublicFilesNeedNoToken(String path) throws Exception {
        HttpResponse<String> response = get(path);

        assertThat(response.statusCode()).as(path).isEqualTo(200);
        assertThat(response.body()).isNotBlank().doesNotContain("tkt_9001");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/favicon.ico"})
    void theFaviconIsPublicEvenThoughThereIsNoFileYet(String path) throws Exception {
        assertThat(get(path).statusCode()).as(path).isNotEqualTo(401);
    }
}
