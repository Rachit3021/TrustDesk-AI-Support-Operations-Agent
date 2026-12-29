package com.trustdesk.auth;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/** The signed-in person, taken from their token. Controllers read it with @RequestAttribute(AuthUser.ATTRIBUTE). */
public record AuthUser(String name, Role role) {

    public static final String ATTRIBUTE = "trustdesk.authUser";

    public enum Role {
        AGENT, MANAGER;

        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Optional<Role> fromWire(String value) {
            return Arrays.stream(values()).filter(r -> r.wire().equalsIgnoreCase(value == null ? "" : value.strip()))
                    .findFirst();
        }
    }

    public boolean isManager() {
        return role == Role.MANAGER;
    }
}
