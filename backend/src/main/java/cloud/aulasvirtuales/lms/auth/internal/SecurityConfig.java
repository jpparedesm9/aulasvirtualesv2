package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.internal.security.PrincipalJwtConverter;
import cloud.aulasvirtuales.lms.auth.internal.security.ProblemAuthHandlers;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http, JwtKeys keys, PrincipalJwtConverter converter, ProblemAuthHandlers handlers,
                              BearerTokenResolver bearerTokenResolver,
                              @Value("${app.platform.admin-api-enabled:true}") boolean adminApi) throws Exception {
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
     * Un Authorization caducado/basura no debe romper endpoints públicos (p.ej. refresh con access token vencido):
     * en ellos el Bearer se ignora. El resto de rutas lo valida como siempre.
     */
    @Bean
    BearerTokenResolver bearerTokenResolver() {
        DefaultBearerTokenResolver delegate = new DefaultBearerTokenResolver();
        PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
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
                paths.matcher("/.well-known/**"));
        return request -> ignored.matches(request) ? null : delegate.resolve(request);
    }
}
