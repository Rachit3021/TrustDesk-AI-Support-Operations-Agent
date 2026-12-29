package com.trustdesk.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Turns a bearer token into a user. Checks the configuration at startup and stops with a clear message if it is wrong.
 *
 * Constant time: both tokens are hashed to 32 bytes and compared with MessageDigest.isEqual, which looks at every
 * byte, and every configured user is checked even after a match. So the time taken does not reveal how much of a
 * guessed token was right, or which user it belonged to. Tokens are never logged.
 */
@Component
@EnableConfigurationProperties(AuthProperties.class)
public class TokenAuthenticator {

    private static final Logger log = LoggerFactory.getLogger(TokenAuthenticator.class);
    static final int MIN_TOKEN_LENGTH = 16;

    private record Entry(byte[] tokenHash, AuthUser user) {
    }

    private final List<Entry> entries = new ArrayList<>();

    public TokenAuthenticator(AuthProperties properties) {
        if (properties.users() == null || properties.users().isEmpty()) {
            throw new IllegalStateException("No users configured: set trustdesk.auth.users[0].name, .role and .token.");
        }
        Set<String> names = new HashSet<>();
        Set<String> tokens = new HashSet<>();
        boolean demoTokens = false;
        for (AuthProperties.User u : properties.users()) {
            if (u.name() == null || u.name().isBlank() || !names.add(u.name().strip())) {
                throw new IllegalStateException("Every trustdesk.auth user needs a unique, non-blank name.");
            }
            AuthUser.Role role = AuthUser.Role.fromWire(u.role()).orElseThrow(() -> new IllegalStateException(
                    "User '" + u.name() + "' has an unknown role '" + u.role() + "'. Use agent or manager."));
            if (u.token() == null || u.token().strip().length() < MIN_TOKEN_LENGTH) {
                throw new IllegalStateException("The token of user '" + u.name() + "' must be at least "
                        + MIN_TOKEN_LENGTH + " characters.");
            }
            if (!tokens.add(u.token().strip())) {
                throw new IllegalStateException("Two users have the same token; every token must be unique.");
            }
            demoTokens |= u.token().startsWith("demo-");
            entries.add(new Entry(sha256(u.token().strip()), new AuthUser(u.name().strip(), role)));
        }
        if (demoTokens) {
            log.warn("Demo login tokens are in use. Set TRUSTDESK_AGENT_TOKEN and TRUSTDESK_MANAGER_TOKEN for anything but a demo.");
        }
    }

    public Optional<AuthUser> authenticate(String presentedToken) {
        if (presentedToken == null || presentedToken.isBlank()) {
            return Optional.empty();
        }
        byte[] presented = sha256(presentedToken.strip());
        AuthUser match = null;
        for (Entry e : entries) {
            // No early exit: every entry is compared
            if (MessageDigest.isEqual(presented, e.tokenHash()) && match == null) {
                match = e.user();
            }
        }
        return Optional.ofNullable(match);
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available in the JDK", e);
        }
    }
}
