package com.trustdesk.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.Optional;
import java.util.Set;

/**
 * Deny by default: every request needs "Authorization: Bearer <token>", except GET or HEAD of the exact public
 * files below. Without a valid token the request stops here with 401 problem+json and never reaches a controller.
 *
 * The public check compares the raw path, exactly. Tomcat decodes "%61" to "a", drops ";x" and merges "//" before
 * choosing a controller, so a rule like "starts with /api/" can be fooled ("/%61pi/tickets", "/api;x/tickets").
 * An exact list of a few files can't: any other spelling is simply not public.
 * The signed-in user is put on the request for the controllers.
 */
@Component
public class BearerTokenFilter extends OncePerRequestFilter {

    private static final String PREFIX = "bearer ";

    /** The only paths anyone may read without a token: the web page and what it loads. */
    static final Set<String> PUBLIC_PATHS = Set.of("/", "/index.html", "/app.css", "/app.js", "/favicon.ico");

    private final TokenAuthenticator authenticator;
    private final JsonMapper json;

    public BearerTokenFilter(TokenAuthenticator authenticator, JsonMapper json) {
        this.authenticator = authenticator;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        boolean read = "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod());
        String rawPath = request.getRequestURI().substring(request.getContextPath().length());
        return read && PUBLIC_PATHS.contains(rawPath);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.length() <= PREFIX.length() || !header.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            unauthorized(request, response, "Send the header 'Authorization: Bearer <token>'.");
            return;
        }
        Optional<AuthUser> user = authenticator.authenticate(header.substring(PREFIX.length()));
        if (user.isEmpty()) {
            unauthorized(request, response, "The token is not valid.");
            return;
        }
        request.setAttribute(AuthUser.ATTRIBUTE, user.get());
        chain.doFilter(request, response);
    }

    private void unauthorized(HttpServletRequest request, HttpServletResponse response, String detail) throws IOException {
        ObjectNode problem = json.createObjectNode()
                .put("type", "about:blank")
                .put("title", "Unauthorized")
                .put("status", 401)
                .put("detail", detail); // no "instance": we don't echo the caller's path back
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"trustdesk\"");
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(json.writeValueAsString(problem));
    }
}
