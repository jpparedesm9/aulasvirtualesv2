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
 * Cadena de seguridad HTTP de la API. Es sin estado (sin sesión ni cookies) y sin CSRF, porque la autenticación es un Bearer JWT
 * ({@code Authorization}), no una cookie. Públicas: {@code /api/public/**}, {@code /.well-known/**}, {@code /internal/**}, la salud y la
 * documentación de la API, el login, refresh y recuperación de contraseña, el inicio y canje de SSO y los webhooks (que se autentican
 * ellos mismos por firma o credencial). {@code /api/platform/**} exige la autoridad {@code PLATFORM_ADMIN}, o se deniega por completo si
 * {@code app.platform.admin-api-enabled} es false. Todo lo demás exige JWT válido; la autorización fina va en {@code @PreAuthorize}
 * (ver {@code PermissionGuard}). Los errores salen como problem+json ({@code ProblemAuthHandlers}).
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    /**
     * El espejo de desarrollo del Worker de contenido SCORM ({@code DevContentController}, perfiles {@code dev} y {@code test}): la
     * contenedora y los archivos del paquete se piden desde un {@code iframe}, sin sesión (el token firmado va en la ruta).
     */
    static final String DEV_SCORM = "/api/dev/scorm/**";

    @Bean
    SecurityFilterChain api(HttpSecurity http, JwtKeys keys, PrincipalJwtConverter converter, ProblemAuthHandlers handlers,
                              BearerTokenResolver bearerTokenResolver, Environment env,
                              @Value("${app.platform.admin-api-enabled:true}") boolean adminApi) throws Exception {
        boolean devScorm = env.matchesProfiles("dev", "test");
        if (devScorm) {
            // R10: solo ahí se quita X-Frame-Options (el aula incrusta la contenedora y esta el módulo; el controlador pone el
            // frame-ancestors del origen firmado). En el resto de la aplicación sigue DENY.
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
                    // Ingreso con Google y Microsoft (inicio y canje en la institución; el regreso central cae en /api/public/**).
                    a.requestMatchers(HttpMethod.POST, "/api/auth/sso/start", "/api/auth/sso/exchange").permitAll();
                    // Webhook de Bunny: público; se autentica por HMAC del cuerpo (BunnyWebhookController).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/bunny-stream").permitAll();
                    // Webhook del servicio de vídeo: público; se autentica por HMAC de los bytes crudos (VideoServiceWebhookController).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/video-service").permitAll();
                    // Webhook de RealtimeKit: público; se autentica por la firma RSA de los bytes crudos (RealtimeKitWebhookController).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/realtimekit").permitAll();
                    // Webhook de PayPal: público; se autentica verificando la firma con PayPal (PayPalWebhookService).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/paypal").permitAll();
                    // Webhook de PagoPlux: público; se autentica con Basic Auth contra los ajustes del portal (WebhookService).
                    a.requestMatchers(HttpMethod.POST, "/api/webhooks/pagoplux").permitAll();
                    // Contenido SCORM en desarrollo: sin sesión; se autentica por el token HMAC de la ruta (DevContentController).
                    // GET y HEAD, como el Worker (los navegadores no mandan HEAD, pero curl y las comprobaciones sí).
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
     * Un Authorization caducado/basura no debe romper endpoints públicos (p.ej. refresh con access token vencido):
     * en ellos el Bearer se ignora. El resto de rutas lo valida como siempre.
     */
    @Bean
    BearerTokenResolver bearerTokenResolver(Environment env) {
        DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
        PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
        // La ruta de contenido SCORM de desarrollo solo existe (y solo se ignora el Bearer) con los perfiles dev y test.
        RequestMatcher devScorm = env.matchesProfiles("dev", "test")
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
                paths.matcher(HttpMethod.POST, "/api/webhooks/paypal"),
                paths.matcher(HttpMethod.POST, "/api/webhooks/pagoplux"),
                devScorm,
                paths.matcher("/.well-known/**"));
        return request -> ignored.matches(request) ? null : delegate.resolve(request);
    }
}
