package dev.bookingapi.demo;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/** Opens the demo page to everyone. Without the "demo" profile these paths fall through to the API's deny rule. */
@Configuration(proxyBeanMethods = false)
@Profile("demo")
@ConditionalOnWebApplication
class DemoSecurityConfig {

    @Bean
    @Order(1)
    SecurityFilterChain demoSecurity(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/demo", "/demo/**", "/webjars/htmx.org/**")
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                // CSRF protection stays on and needs a session, created before the page starts to stream.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.ALWAYS))
                .exceptionHandling(errors -> errors.accessDeniedHandler((request, response, e) -> {
                    response.setStatus(403);
                    response.setContentType("text/html;charset=UTF-8");
                    response.getWriter().write(
                            "<p class=\"notice problem\" role=\"alert\">This page has expired. Reload it and try again.</p>");
                }))
                .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(
                        "default-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'")))
                .build();
    }
}
