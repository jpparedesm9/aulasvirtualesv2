package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.internal.security.PrincipalJwtConverter;
import cloud.aulasvirtuales.lms.auth.internal.security.ProblemAuthHandlers;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.header.writers.frameoptions.XFrameOptionsHeaderWriter;
import org.springframework.security.web.header.writers.frameoptions.XFrameOptionsHeaderWriter.XFrameOptionsMode;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Class: SecurityConfig
 *
 * The API's HTTP security chain. It is stateless (no session or cookies) and has no CSRF, because authentication is a Bearer JWT
 * ({@code Authorization}), not a cookie. Public: {@code /api/public/**}, {@code /.well-known/**}, {@code /internal/**}, health and the
 * API documentation, login, refresh and password recovery, SSO start and redemption, and the webhooks (which authenticate
 * themselves by signature or credential). {@code /api/platform/**} requires the {@code PLATFORM_ADMIN} authority, or is denied entirely
 * if {@code app.platform.admin-api-enabled} is false. Everything else requires a valid JWT; fine-grained authorization goes in
 * {@code @PreAuthorize} (see {@code PermissionGuard}). Errors come out as problem+json ({@code ProblemAuthHandlers}).
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    /**
     * The backend's copy of the SCORM content Worker ({@code DevContentController}, with {@code app.scorm.backend-delivery}): the
     * container and the package files are requested from an {@code iframe}, with no session (the signed token is in the path).
     */
    static final String DEV_SCORM = "/api/dev/scorm/**";

    @Bean
    SecurityFilterChain api(HttpSecurity http, JwtKeys keys, PrincipalJwtConverter converter, ProblemAuthHandlers handlers,
                              BearerTokenResolver bearerTokenResolver, Environment env,
                              @Value("${app.platform.admin-api-enabled:true}") boolean adminApi) throws Exception {
        // The route exists when the backend delivers SCORM content (app.scorm.backend-delivery; on in dev and test).
        boolean devScorm = env.getProperty("app.scorm.backend-delivery", Boolean.class, false);
        if (devScorm) {
            // R10: only there X-Frame-Options is removed (the classroom embeds the container and this one the module; the controller sets
            // the signed origin's frame-ancestors). In the rest of the application it stays DENY.
            RequestMatcher devScormPaths = PathPatternRequestMatcher.withDefaults().matcher(DEV_SCORM);
            http.headers(h -> h
                    .frameOptions(f -> f.disable())
                    .addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(new NegatedRequestMatcher(devScormPaths),
                            new XFrameOptionsHeaderWriter(XFrameOptionsMode.DENY))));
        }
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> {
                    a.requestMatchers("/api/public/**", "/.well-known/**", "/internal/**",
                            "/actuator/health/**", "/actuator/info", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll();
                    a.requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/refresh",
                            "/api/auth/password-reset/request", "/api/auth/password-reset/confirm").permitAll();
                    // Sign-in with Google and Microsoft (start and redemption at the institution; the central return lands on /api/public/**).
                    a.requestMatchers(HttpMethod.POST, "/api/auth/sso/start", "/api/auth/sso/exchange").permitAll();
                    // Bunny webhook: public; authenticates by HMAC of the body (BunnyWebhookController).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/bunny-stream").permitAll();
                    // Video service webhook: public; authenticates by HMAC of the raw bytes (VideoServiceWebhookController).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/video-service").permitAll();
                    // RealtimeKit webhook: public; authenticates by the RSA signature of the raw bytes (RealtimeKitWebhookController).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/realtimekit").permitAll();
                    // Nexora webhook: public; authenticates by the HMAC of the raw bytes (NexoraWebhookController).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/nexora").permitAll();
                    // PayPal webhook: public; authenticates by verifying the signature with PayPal (PayPalWebhookService).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/paypal").permitAll();
                    // PagoPlux webhook: public; authenticates with Basic Auth against the portal settings (WebhookService).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/pagoplux").permitAll();
                    // SCORM content in development: no session; authenticates by the path's HMAC token (DevContentController).
                    // GET and HEAD, like the Worker (browsers do not send HEAD, but curl and health checks do).
                    if (devScorm) {
                        a.requestMatchers(HttpMethod.GET, DEV_SCORM).permitAll();
                        a.requestMatchers(HttpMethod.HEAD, DEV_SCORM).permitAll();
                    }
                    if (adminApi) a.requestMatchers("/api/platform/**").hasAuthority("PLATFORM_ADMIN");
                    else a.requestMatchers("/api/platform/**").denyAll();
                    a.anyRequest().authenticated();
                })
                .oauth2ResourceServer(o -> o
                        .bearerTokenResolver(bearerTokenResolver)
                        .jwt(j -> j.decoder(keys.decoder()).jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint(handlers)
                        .accessDeniedHandler(handlers))
                .exceptionHandling(e -> e.authenticationEntryPoint(handlers).accessDeniedHandler(handlers))
                .build();
    }

    /**
     * Function: bearerTokenResolver
     *
     * An expired/garbage Authorization must not break public endpoints (e.g. refresh with an expired access token):
     * on them the Bearer is ignored. The rest of the routes validate it as usual.
     */
    @Bean
    BearerTokenResolver bearerTokenResolver(Environment env) {
        DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
        PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
        // The SCORM content route only exists (and the Bearer is only ignored) when the backend delivers SCORM content.
        RequestMatcher devScorm = env.getProperty("app.scorm.backend-delivery", Boolean.class, false)
                ? new OrRequestMatcher(paths.matcher(HttpMethod.GET, DEV_SCORM), paths.matcher(HttpMethod.HEAD, DEV_SCORM))
                : request -> false;
        RequestMatcher ignored = new OrRequestMatcher(
                paths.matcher(HttpMethod.POST, "/api/auth/login"),
                paths.matcher(HttpMethod.POST, "/api/auth/refresh"),
                paths.matcher(HttpMethod.POST, "/api/auth/password-reset/**"),
                paths.matcher(HttpMethod.POST, "/api/auth/sso/start"),
                paths.matcher(HttpMethod.POST, "/api/auth/sso/exchange"),
                paths.matcher("/api/public/**"),
                paths.matcher(HttpMethod.POST, "/api/webhooks/bunny-stream"),
                paths.matcher(HttpMethod.POST, "/api/webhooks/video-service"),
                paths.matcher(HttpMethod.POST, "/api/webhooks/realtimekit"),
                paths.matcher(HttpMethod.POST, "/api/webhooks/nexora"),
                paths.matcher(HttpMethod.POST, "/api/webhooks/paypal"),
                paths.matcher(HttpMethod.POST, "/api/webhooks/pagoplux"),
                devScorm,
                paths.matcher("/.well-known/**"));
        return request -> ignored.matches(request) ? null : delegate.resolve(request);
    }
}
