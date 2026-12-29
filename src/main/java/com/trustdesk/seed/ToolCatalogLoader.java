package com.trustdesk.seed;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;

/**
 * Loads data/tool_actions.json into tool_catalog on every start.
 * Each row is overwritten from the file, so a changed catalog reaches the database.
 */
@Component
@Order(3)
public class ToolCatalogLoader implements ApplicationRunner {

    private final JdbcTemplate jdbc;
    private final Path dataDir;
    private final JsonMapper json = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    public ToolCatalogLoader(JdbcTemplate jdbc, @Value("${trustdesk.data-dir}") Path dataDir) {
        this.jdbc = jdbc;
        this.dataDir = dataDir;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        List<ToolSeed> tools = json.readValue(dataDir.resolve("tool_actions.json").toFile(),
                new TypeReference<List<ToolSeed>>() {});
        for (ToolSeed t : tools) {
            jdbc.update("""
                    INSERT INTO tool_catalog (tool_name, description, risk_level, requires_human_approval,
                                              allowed_categories, required_fields, max_amount_inr)
                    VALUES (?, ?, ?, ?, ?::jsonb, ?::jsonb, ?)
                    ON CONFLICT (tool_name) DO UPDATE SET
                        description = EXCLUDED.description,
                        risk_level = EXCLUDED.risk_level,
                        requires_human_approval = EXCLUDED.requires_human_approval,
                        allowed_categories = EXCLUDED.allowed_categories,
                        required_fields = EXCLUDED.required_fields,
                        max_amount_inr = EXCLUDED.max_amount_inr
                    """,
                    t.toolName(), t.description(), t.riskLevel(), t.requiresHumanApproval(),
                    json.writeValueAsString(t.allowedCategories()), json.writeValueAsString(t.requiredFields()),
                    t.maxAmountInr());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    record ToolSeed(String toolName, String description, String riskLevel, boolean requiresHumanApproval,
                    List<String> allowedCategories, List<String> requiredFields, BigDecimal maxAmountInr) {
    }
}
