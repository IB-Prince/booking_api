package dev.bookingapi.tenant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Turns a valid X-API-Key header into an authenticated request whose principal is the tenant id.
 * Not a bean on purpose: Spring Boot would also register it outside the security chain.
 */
class ApiKeyFilter extends OncePerRequestFilter {

    static final String HEADER = "X-API-Key";

    private final TenantService tenants;
    private final HandlerExceptionResolver errors;

    ApiKeyFilter(TenantService tenants, HandlerExceptionResolver errors) {
        this.tenants = tenants;
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String apiKey = request.getHeader(HEADER);
        if (apiKey != null) {
            Optional<UUID> found;
            try {
                found = tenants.findIdByApiKey(apiKey);
            } catch (RuntimeException e) {
                // Filters run before Spring MVC, so the error handlers have to be called by hand.
                if (errors.resolveException(request, response, null, e) == null) {
                    throw e;
                }
                return;
            }
            found.ifPresent(tenantId -> {
                SecurityContext context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(new PreAuthenticatedAuthenticationToken(tenantId, null, List.of()));
                SecurityContextHolder.setContext(context);
            });
        }
        chain.doFilter(request, response);
    }
}
