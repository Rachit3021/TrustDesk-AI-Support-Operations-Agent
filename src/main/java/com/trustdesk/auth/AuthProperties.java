package com.trustdesk.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Demo users from configuration (trustdesk.auth.users[n].name / role / token).
 * The defaults in application.properties can be replaced with environment variables
 * (TRUSTDESK_AGENT_TOKEN, TRUSTDESK_MANAGER_TOKEN, ...).
 */
@ConfigurationProperties("trustdesk.auth")
public record AuthProperties(List<User> users) {

    public record User(String name, String role, String token) {
    }
}
