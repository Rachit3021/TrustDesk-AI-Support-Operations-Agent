package com.trustdesk.auth;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

/** Who the token belongs to. The web page calls it to check a token at login and to show agent or manager. */
@RestController
public class MeController {

    public record Me(String name, String role) {
    }

    @GetMapping("/api/me")
    public Me me(@RequestAttribute(AuthUser.ATTRIBUTE) AuthUser user) {
        return new Me(user.name(), user.role().wire());
    }
}
