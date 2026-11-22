package cloud.aulasvirtuales.lms.auth.internal.sso;

import cloud.aulasvirtuales.lms.auth.SsoProviders;
import cloud.aulasvirtuales.lms.auth.internal.TokenService;
import cloud.aulasvirtuales.lms.auth.internal.sso.domain.SsoFlow;
import cloud.aulasvirtuales.lms.auth.internal.sso.domain.SsoPass;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.OidcClient;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.OidcProperties;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.SsoFailure;
import cloud.aulasvirtuales.lms.auth.internal.sso.oidc.VerifiedIdentity;
import cloud.aulasvirtuales.lms.auth.internal.sso.repo.SsoFlowRepository;
import cloud.aulasvirtuales.lms.auth.internal.sso.repo.SsoPassRepository;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccount.UserStatusView;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Class: SsoService
 *
 * Las tres piezas del servidor del ingreso con Google y Microsoft (spec §5):
 *
 * - {@link #start}, en la institución: crea un flujo de un solo uso ({@code state}, {@code nonce}, verificador PKCE, host de regreso,
 *   {@code next} saneado, vínculo del navegador) y devuelve la URL del proveedor y el vínculo, que el BFF guarda en la cookie
 *   {@code av_sso}.
 * - {@link #callback}, en el dominio principal y sin institución: consume el flujo, valida el ID token, resuelve la cuenta en la
 *   institución del flujo y emite un pase de 60 s atado a institución, cuenta y vínculo; devuelve la dirección de vuelta al host
 *   de la institución (que sale siempre del flujo guardado, nunca de la petición).
 * - {@link #exchange}, en la institución: pase + vínculo → los tokens de sesión de siempre.
 *
 * Los valores aleatorios son 32 bytes de {@link SecureRandom} en base64url; en la base solo su SHA-256 ({@link TokenService#hash}),
 * salvo el {@code nonce} y el verificador, que hacen falta en claro para el canje. Nunca se registran {@code state}, {@code code},
 * pases, vínculos ni correos completos.
 */
@Service
public class SsoService {

    private static final Logger log = LoggerFactory.getLogger(SsoService.class);

    private static final Set<String> PROVIDERS = Set.of("google", "microsoft");
    /** Tope de los valores opacos que llegan del navegador o del proveedor (los nuestros miden 43). */
    private static final int MAX_OPAQUE = 256;
    /** Los {@code code} de Microsoft pasan del kilobyte. */
    private static final int MAX_CODE = 4096;
    private static final int MAX_NEXT = 1024;

    /**
     * Class: Started
     *
     * Resultado de iniciar el ingreso.
     *
     * Parameters:
     *
     *    authorizationUrl - URL del proveedor a la que redirigir a la persona.
     *    binding          - Vínculo del navegador que el BFF guarda en la cookie {@code av_sso}.
     */
    public record Started(String authorizationUrl, String binding) { }

    private final OidcClient oidc;
    private final OidcProperties props;
    private final SsoProviders providers;
    private final TenantSignInStore store;
    private final SsoAccountResolver resolver;
    private final SsoFlowRepository flows;
    private final SsoPassRepository passes;
    private final TenantLookup tenants;
    private final UserAccounts accounts;
    private final TokenService tokens;
    private final SecureRandom random = new SecureRandom();

    public SsoService(OidcClient oidc, OidcProperties props, SsoProviders providers, TenantSignInStore store, SsoAccountResolver resolver,
                      SsoFlowRepository flows, SsoPassRepository passes, TenantLookup tenants, UserAccounts accounts, TokenService tokens) {
        this.oidc = oidc;
        this.props = props;
        this.providers = providers;
        this.store = store;
        this.resolver = resolver;
        this.flows = flows;
        this.passes = passes;
        this.tenants = tenants;
        this.accounts = accounts;
        this.tokens = tokens;
    }

    // ------------------------------------------------------------------ 1. inicio, en la institución

    /**
     * Function: start
     *
     * Inicio en la institución en contexto. {@code requestHost} es el host de la petición (el reenviado por el BFF), que
     * {@code TenantContextFilter} ya resolvió a esta institución: será el host de regreso. Proveedor desconocido, sin credenciales
     * de la plataforma o no activado en la institución → 422 {@code VALIDATION} con {@code errors[0].reason = not_enabled}; fallo del
     * descubrimiento → lo mismo con {@code failed}.
     *
     * Parameters:
     *
     *    provider    - Proveedor ({@code google} o {@code microsoft}).
     *    next        - Ruta interna a la que volver tras el ingreso; se sanea y se descarta si no es una ruta relativa segura.
     *    requestHost - Host de la petición.
     *
     * Returns:
     *
     *    La URL del proveedor y el vínculo del navegador.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si el contexto es de plataforma.
     */
    public Started start(String provider, String next, String requestHost) {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
        UUID tenantId = TenantContext.require();
        if (provider == null || !PROVIDERS.contains(provider) || !providers.configured(provider)
                || store.find(provider).filter(TenantSignInConfig::enabled).isEmpty()) {
            throw unavailable("not_enabled");
        }
        String state = randomToken(), nonce = randomToken(), verifier = randomToken(), binding = randomToken();
        String url;
        try {
            url = oidc.authorizationUrl(provider, state, nonce, challenge(verifier)).toString();
        } catch (SsoFailure e) {
            throw unavailable(e.code());
        }
        flows.save(new SsoFlow(TokenService.hash(state), tenantId, provider, nonce, verifier, returnHost(tenantId, requestHost),
                sanitizeNext(next), TokenService.hash(binding), Instant.now().plus(props.flowTtl())));
        return new Started(url, binding);
    }

    // ------------------------------------------------------------------ 2. regreso central, en el dominio principal

    /**
     * Function: callback
     *
     * Regreso del proveedor (contexto de plataforma). Devuelve {@code ORIGEN/bff/sso/finish?pase=…},
     * {@code ORIGEN/login?sso_error=CÓDIGO[&next=…]} (origen: {@link #returnOrigin}) o {@code null} si el {@code state} es
     * desconocido o ya se usó (no se sabe a qué institución volver). Un flujo caducado que aún no se purgó, o de una institución que
     * ya no está activa, vuelve a su institución con {@code failed}.
     * Nunca lanza: cualquier fallo tras consumir el flujo acaba en {@code failed}.
     *
     * Parameters:
     *
     *    provider - Proveedor por el que llegó el regreso; debe coincidir con el del flujo.
     *    state    - Valor {@code state} devuelto por el proveedor.
     *    code     - Código de autorización.
     *    error    - Error devuelto por el proveedor, si lo hubo.
     *
     * Returns:
     *
     *    La dirección a la que redirigir a la persona, o null si el {@code state} no se conoce.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si el contexto no es de plataforma.
     */
    public String callback(String provider, String state, String code, String error) {
        if (!TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
        if (state == null || state.isBlank() || state.length() > MAX_OPAQUE) return null;
        SsoFlow flow = flows.consumeByStateHash(TokenService.hash(state)).orElse(null);
        if (flow == null) {
            log.info("sso return with an unknown or already used state");
            return null;
        }
        String origin = returnOrigin(flow);
        if (origin == null) return null;
        try {
            UUID userId = signIn(flow, provider, code, error);
            String pass = randomToken();
            passes.save(new SsoPass(TokenService.hash(pass), flow.getTenantId(), userId, flow.getBindingHash(),
                    Instant.now().plus(props.passTtl())));
            log.info("sso {} sign-in for tenant {} resolved user {}", flow.getProvider(), flow.getTenantId(), userId);
            return origin + "/bff/sso/finish?pase=" + pass;
        } catch (SsoFailure e) {
            log.info("sso {} sign-in for tenant {} ended in {} ({})", flow.getProvider(), flow.getTenantId(), e.code(), e.getMessage());
            return loginWithError(origin, flow.getNextPath(), e.code());
        } catch (RuntimeException e) {
            log.error("sso {} sign-in for tenant {} failed unexpectedly: {}", flow.getProvider(), flow.getTenantId(), e.getClass().getName());
            return loginWithError(origin, flow.getNextPath(), "failed");
        }
    }

    /**
     * Function: returnOrigin
     *
     * Origen (esquema, host y puerto, si procede) de la vuelta: el host guardado en el flujo si sigue siendo un host verificado de esa
     * institución (un dominio propio pudo dejar de estarlo en los 10 minutos del flujo); si no, su host principal. {@code null} si la
     * institución ya no existe o la consulta falla (el Worker manda entonces a la portada con el aviso genérico).
     */
    private String returnOrigin(SsoFlow flow) {
        try {
            String host = tenants.resolveHost(flow.getReturnHost()).filter(flow.getTenantId()::equals).isPresent() ? flow.getReturnHost()
                    : tenants.byId(flow.getTenantId()).map(TenantInfo::primaryHostname).orElse(null);
            return host == null ? null : props.returnOrigin(host);
        } catch (RuntimeException e) {
            log.error("sso return host lookup for tenant {} failed: {}", flow.getTenantId(), e.getClass().getName());
            return null;
        }
    }

    /**
     * Function: signIn
     *
     * Del flujo consumido a la cuenta que entra; lanza {@link SsoFailure} con el aviso para la persona.
     */
    private UUID signIn(SsoFlow flow, String provider, String code, String error) {
        if (flow.isExpired(Instant.now())) throw SsoFailure.failed("flow expired");
        if (!flow.getProvider().equals(provider)) throw SsoFailure.failed("callback provider does not match the flow");
        if (tenants.byId(flow.getTenantId()).filter(t -> t.status() == TenantStatus.ACTIVE).isEmpty()) {
            throw SsoFailure.failed("institution no longer active");
        }
        if (error != null && !error.isBlank()) {
            if ("access_denied".equals(error)) throw new SsoFailure("cancelled", "provider returned access_denied");
            throw SsoFailure.failed("provider returned an error");
        }
        if (code == null || code.isBlank() || code.length() > MAX_CODE) throw SsoFailure.failed("missing or oversized code");
        // La institución pudo desactivar el proveedor (o la plataforma retirar sus credenciales) mientras la persona estaba en él.
        TenantSignInConfig cfg = TenantContext.runAs(flow.getTenantId(), () -> store.find(flow.getProvider()))
                .filter(TenantSignInConfig::enabled).orElse(null);
        if (cfg == null || !providers.configured(flow.getProvider())) throw new SsoFailure("not_enabled", "provider no longer enabled");
        VerifiedIdentity id = oidc.exchange(flow.getProvider(), code, flow.getCodeVerifier(), flow.getNonce());
        return resolver.resolve(flow.getTenantId(), id, cfg);
    }

    private static String loginWithError(String origin, String next, String ssoError) {
        String url = origin + "/login?sso_error=" + ssoError;
        return next == null ? url : url + "&next=" + URLEncoder.encode(next, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ 3. canje, en la institución

    /**
     * Function: exchange
     *
     * Canjea el pase por los tokens de sesión de siempre en la institución en contexto. El pase se gasta en el primer intento de esta
     * institución aunque el vínculo no coincida. Inválido, usado, caducado, de otra institución, con otro vínculo o de una cuenta que
     * dejó de estar activa → {@code INVALID_CREDENTIALS} (401). Si sale bien, anota el último ingreso de la cuenta.
     *
     * Parameters:
     *
     *    pase      - Pase recibido en la vuelta.
     *    binding   - Vínculo del navegador (cookie {@code av_sso}).
     *    userAgent - Agente de usuario del cliente.
     *    ip        - IP del cliente.
     *
     * Returns:
     *
     *    El par de tokens de sesión.
     *
     * Throws:
     *
     *    DomainException con {@code INVALID_CREDENTIALS} en los casos descritos.
     */
    public TokenService.TokenPair exchange(String pase, String binding, String userAgent, String ip) {
        if (TenantContext.isPlatform() || pase == null || pase.isBlank() || pase.length() > MAX_OPAQUE) throw invalidPass("malformed");
        UUID tenantId = TenantContext.require();
        SsoPass pass = passes.consume(TokenService.hash(pase), tenantId, Instant.now())
                .orElseThrow(() -> invalidPass("unknown, used, expired or from another institution"));
        String presented = binding == null || binding.length() > MAX_OPAQUE ? "" : TokenService.hash(binding);
        if (!MessageDigest.isEqual(pass.getBindingHash().getBytes(StandardCharsets.UTF_8), presented.getBytes(StandardCharsets.UTF_8))) {
            throw invalidPass("browser binding mismatch");
        }
        UserAccount user = accounts.findById(pass.getUserId()).filter(u -> u.status() == UserStatusView.ACTIVE)
                .orElseThrow(() -> invalidPass("account no longer active"));
        accounts.touchLastLogin(user.id());   // el ingreso cuenta aquí (spec §5.4); no toca el bloqueo por intentos de contraseña
        return tokens.issueUserTokens(user.id(), user.locale(), userAgent, ip);
    }

    private static DomainException invalidPass(String reason) {
        log.warn("sso pass rejected: {}", reason);
        return new DomainException(ErrorCode.INVALID_CREDENTIALS);
    }

    // ------------------------------------------------------------------ ayudas

    private static DomainException unavailable(String ssoError) {
        return new DomainException(ErrorCode.VALIDATION).withProperty("errors", List.of(Map.of("field", "provider", "reason", ssoError)));
    }

    /**
     * Function: returnHost
     *
     * El host de la petición, normalizado como lo hace {@code TenantContextFilter} (minúsculas, sin puerto ni punto final). Se
     * comprueba que sigue resolviendo a esta institución; si no (no debería pasar), se vuelve a su host principal.
     */
    private String returnHost(UUID tenantId, String requestHost) {
        String host = normalizeHost(requestHost);
        if (!host.isEmpty() && tenants.resolveHost(host).filter(tenantId::equals).isPresent()) return host;
        return tenants.byId(tenantId).map(TenantInfo::primaryHostname).orElseThrow(() -> new DomainException(ErrorCode.TENANT_NOT_FOUND));
    }

    /**
     * Function: normalizeHost
     *
     * Parameters:
     *
     *    raw - Host crudo.
     *
     * Returns:
     *
     *    El host en minúsculas, sin puerto ni puntos finales; vacío si es null o un IPv6 literal.
     */
    static String normalizeHost(String raw) {
        if (raw == null) return "";
        String h = raw.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[")) return "";   // IPv6 literal: nunca es el host de una institución
        int colon = h.indexOf(':');
        if (colon >= 0) h = h.substring(0, colon);
        int end = h.length();
        while (end > 0 && h.charAt(end - 1) == '.') end--;
        return h.substring(0, end);
    }

    /**
     * Function: sanitizeNext
     *
     * Solo una ruta relativa de la propia institución ({@code /…}); cualquier otra cosa se descarta ({@code null}): {@code //host},
     * {@code /\host}, esquemas, espacios o caracteres de control (el navegador quita tabuladores y saltos y {@code /\t/evil} sería
     * {@code //evil}), y valores de más de {@value #MAX_NEXT} caracteres. Evita redirecciones abiertas.
     *
     * Parameters:
     *
     *    next - Ruta pedida por el cliente.
     *
     * Returns:
     *
     *    La misma ruta si es segura; null en otro caso.
     */
    static String sanitizeNext(String next) {
        if (next == null || next.isEmpty() || next.length() > MAX_NEXT || next.charAt(0) != '/') return null;
        if (next.length() > 1 && (next.charAt(1) == '/' || next.charAt(1) == '\\')) return null;
        for (int i = 0; i < next.length(); i++) {
            char c = next.charAt(i);
            if (c <= 0x20 || c == 0x7f || c == '\\') return null;
        }
        return next;
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** PKCE S256: base64url sin relleno del SHA-256 del verificador. */
    private static String challenge(String verifier) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
