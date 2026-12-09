package lk.dolu.docsubmit.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.SecurityFilterChain;

import java.util.Arrays;

/**
 * JWT bearer-token auth against the stack's Keycloak realm, matching
 * vami-plain-fhir's SecurityConfig: same scope-based authorization shape
 * (read/write by HTTP method), same dev-profile escape hatch, same
 * fail-closed default (anyRequest() denied unless explicitly allowed).
 *
 * <h2>Scopes</h2>
 * <ul>
 *   <li>{@code docsubmit:write} -- POST /document/submit. Granted to HHIMS
 *       (or whatever system submits documents on its behalf).</li>
 *   <li>{@code docsubmit:read} -- GET /document (the audit/admin log).
 *       Granted to whoever is allowed to see submission history.</li>
 * </ul>
 *
 * <h2>The bundled static pages (index.html, admin.html) are reference-only
 * now</h2>
 * <p>They make their own unauthenticated browser fetch() calls with no
 * login flow. Rather than build a browser login just for them, they are
 * left as developer/demo tools -- exercise the real API via curl with a
 * bearer token, or Swagger UI's "Authorize" button, once this is enabled.
 * The static files themselves, and swagger-ui.html/v3/api-docs, stay
 * reachable (so Swagger can be used to get a token flow going) but the API
 * calls they make will 401 without a token.
 *
 * <h2>CSRF</h2>
 * <p>Disabled: this is a stateless REST API using Bearer tokens, not
 * cookies -- same reasoning as vami-plain-fhir's SecurityConfig.
 */
@Configuration
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    private final Environment environment;

    public SecurityConfig(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    void warnInsecureConfig() {
        if (Arrays.asList(environment.getActiveProfiles()).contains("dev")) {
            log.warn("*** SECURITY WARNING: Spring profile 'dev' is active -- "
                    + "all endpoints are unauthenticated. DO NOT run this profile in production. ***");
        }
    }

    @Bean
    @Profile("!dev")
    public SecurityFilterChain productionFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // Liveness/readiness probe.
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        // Static reference pages, API docs, and /emr-context (mocked demo
                        // data only -- hardcoded fake PHN etc, see EmrContextController's
                        // own javadoc) stay reachable without a token. The real API calls
                        // the pages make underneath (submit, GET /document) still require
                        // one. Swagger UI's own "Authorize" button needs these pages to
                        // load before a token can even be entered.
                        .requestMatchers("/", "/index.html", "/admin.html",
                                "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**",
                                "/emr-context", "/emr-context/**").permitAll()
                        // Referral API (push a study to Central). Open by decision: this MVP runs against a mock
                        // HHMIS and synthetic patients only. Put authentication here before any real use.
                        .requestMatchers("/api/imaging/referrals", "/api/imaging/referrals/**").permitAll()
                        // Writes: HHIMS submitting a document.
                        .requestMatchers(HttpMethod.POST, "/document/submit").hasAuthority("SCOPE_docsubmit:write")
                        // Reads: the audit/admin log.
                        .requestMatchers(HttpMethod.GET, "/document").hasAuthority("SCOPE_docsubmit:read")
                        .requestMatchers(HttpMethod.GET, "/document/**").hasAuthority("SCOPE_docsubmit:read")
                        // Same conservative pattern as vami-plain-fhir: fail closed
                        // rather than silently falling through to a weaker rule.
                        .requestMatchers("/document/**").denyAll()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(new BearerTokenAuthenticationEntryPoint())
                        .accessDeniedHandler(new BearerTokenAccessDeniedHandler()));
        return http.build();
    }

    /** Reads the "scope" claim, space-separated, each value -> SCOPE_-prefixed GrantedAuthority (Spring default). */
    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter scopeConverter = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(scopeConverter);
        return converter;
    }

    /**
     * Dev-only filter chain: everything open, no JWT required. Only active
     * with --spring.profiles.active=dev -- never the default -- so a
     * forgotten profile flag fails closed (production chain), not open.
     */
    @Bean
    @Profile("dev")
    public SecurityFilterChain devFilterChain(HttpSecurity http) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        return http.build();
    }
}
