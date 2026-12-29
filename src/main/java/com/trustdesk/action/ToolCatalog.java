package com.trustdesk.action;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/** Reads the tool_catalog table (loaded from data/tool_actions.json). */
@Repository
public class ToolCatalog {

    /** One tool as the catalog describes it. */
    public record ToolDefinition(String toolName, String description, String riskLevel, boolean requiresHumanApproval,
                                 List<String> allowedCategories, List<String> requiredFields, BigDecimal maxAmountInr) {
    }

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public ToolCatalog(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Optional<ToolDefinition> find(String toolName) {
        return jdbc.query("""
                SELECT tool_name, description, risk_level, requires_human_approval,
                       allowed_categories::text AS allowed_categories, required_fields::text AS required_fields,
                       max_amount_inr
                FROM tool_catalog WHERE tool_name = ?
                """, this::map, toolName).stream().findFirst();
    }

    private ToolDefinition map(ResultSet rs, int rowNum) throws SQLException {
        TypeReference<List<String>> strings = new TypeReference<>() {};
        return new ToolDefinition(
                rs.getString("tool_name"),
                rs.getString("description"),
                rs.getString("risk_level"),
                rs.getBoolean("requires_human_approval"),
                json.readValue(rs.getString("allowed_categories"), strings),
                json.readValue(rs.getString("required_fields"), strings),
                rs.getBigDecimal("max_amount_inr"));
    }
}
