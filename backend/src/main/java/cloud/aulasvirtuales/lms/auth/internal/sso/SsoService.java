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
 * The three server pieces of Google and Microsoft sign-in (spec §5):
 *
 * - {@link #start}, at the institution: creates a single-use flow ({@code state}, {@code nonce}, PKCE verifier, return host,
 *   sanitized {@code next}, browser binding, client) and returns the provider URL and the binding, which the BFF stores in the
 *   {@code av_sso} cookie (the mobile app keeps it itself).
 * - {@link #callback}, on the main domain and without an institution: consumes the flow, validates the ID token, resolves the account at
 *   the flow's institution and issues a 60 s pass tied to institution, account and binding; returns the return address, either to the
 *   institution's host or to the mobile app's scheme (which always comes from the stored flow, never from the request).
 * - {@link #exchange}, at the institution: pass + binding -> the usual session tokens.
 *
 * The random values are 32 bytes of {@link SecureRandom} in base64url; in the database only their SHA-256 ({@link TokenService#hash}),
 * except for the {@code nonce} and the verifier, which are needed in the clear for the redemption. {@code state}, {@code code},
 * passes, bindings and full emails are never logged.
 */
@Service
public class SsoService {

    private static final Logger log = LoggerFactory.getLogger(SsoService.class);

    private static final Set<String> PROVIDERS = Set.of("google", "microsoft");
    /** Cap on the opaque values that arrive from the browser or the provider (ours measure 43). */
    private static final int MAX_OPAQUE = 256;
    /** Microsoft's {@code code} values exceed a kilobyte. */
    private static final int MAX_CODE = 4096;
    private static final int MAX_NEXT = 1024;
    /** Values of {@code sso_flow.client}: who started the flow, and therefore where it returns to. */
    private static final String CLIENT_WEB = "web";
    private static final String CLIENT_APP = "app";

    /**
     * Class: Started
     *
     * Result of starting the sign-in.
     *
     * Parameters:
     *
     *    authorizationUrl - Provider URL to redirect the person to.
     *    binding          - Browser binding that the BFF stores in the {@code av_sso} cookie.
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

    // ------------------------------------------------------------------ 1. start, at the institution

    /**
     * Function: start
     *
     * Start of a flow from the web: {@link #start(String, String, String, String)} with the {@code web} client.
     *
     * Parameters:
     *
     *    provider    - Provider ({@code google} or {@code microsoft}).
     *    next        - Internal path to return to after sign-in.
     *    requestHost - Request host.
     *
     * Returns:
     *
     *    The provider URL and the browser binding.
     */
    public Started start(String provider, String next, String requestHost) {
        return start(provider, next, requestHost, CLIENT_WEB);
    }

    /**
     * Function: start
     *
     * Start at the institution in context. {@code requestHost} is the request's host (the one forwarded by the BFF), which
     * {@code TenantContextFilter} has already resolved to this institution: it will be the return host. Unknown provider, without platform
     * credentials or not enabled at the institution -> 422 {@code VALIDATION} with {@code errors[0].reason = not_enabled}; discovery
     * failure -> the same with {@code failed}.
     *
     * Parameters:
     *
     *    provider    - Provider ({@code google} or {@code microsoft}).
     *    next        - Internal path to return to after sign-in; it is sanitized and discarded if it is not a safe relative path.
     *                  Ignored for app flows.
     *    requestHost - Request host.
     *    client      - {@code app} if the mobile app starts the flow; any other value, or null, is the web.
     *
     * Returns:
     *
     *    The provider URL and the browser binding.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if the context is the platform one.
     */
    public Started start(String provider, String next, String requestHost, String client) {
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
        boolean app = CLIENT_APP.equals(client);
        flows.save(new SsoFlow(TokenService.hash(state), tenantId, provider, nonce, verifier, returnHost(tenantId, requestHost),
                app ? null : sanitizeNext(next), TokenService.hash(binding), Instant.now().plus(props.flowTtl()),
                app ? CLIENT_APP : CLIENT_WEB));
        return new Started(url, binding);
    }

    // ------------------------------------------------------------------ 2. central return, on the main domain

    /**
     * Function: callback
     *
     * Return from the provider (platform context). For a web flow, returns {@code ORIGIN/bff/sso/finish?pase=…} or
     * {@code ORIGIN/login?sso_error=CODE[&next=…]} (origin: {@link #returnOrigin}); for an app flow,
     * {@link OidcProperties#appReturn} with {@code pase=…} or {@code error=CODE}. Returns {@code null} if the {@code state} is
     * unknown or was already used (it is not known where to return to). An expired flow that has not been purged yet, or one of an
     * institution that is no longer active, returns with {@code failed}.
     * It never throws: any failure after consuming the flow ends up as {@code failed}.
     *
     * Web or app is read only from the stored flow, never from this request.
     *
     * Parameters:
     *
     *    provider - Provider through which the return arrived; it must match the flow's.
     *    state    - {@code state} value returned by the provider.
     *    code     - Authorization code.
     *    error    - Error returned by the provider, if any.
     *
     * Returns:
     *
     *    The address to redirect the person to, or null if the {@code state} is not known.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if the context is not the platform one.
     */
    public String callback(String provider, String state, String code, String error) {
        if (!TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
        if (state == null || state.isBlank() || state.length() > MAX_OPAQUE) return null;
        SsoFlow flow = flows.consumeByStateHash(TokenService.hash(state)).orElse(null);
        if (flow == null) {
            log.info("sso return with an unknown or already used state");
            return null;
        }
        // An app flow needs no return host, so it is decided first: it gets back to the app even if the host lookup would fail.
        boolean app = CLIENT_APP.equals(flow.getClient());
        String origin = app ? null : returnOrigin(flow);
        if (!app && origin == null) return null;
        try {
            UUID userId = signIn(flow, provider, code, error);
            String pass = randomToken();
            passes.save(new SsoPass(TokenService.hash(pass), flow.getTenantId(), userId, flow.getBindingHash(),
                    Instant.now().plus(props.passTtl())));
            log.info("sso {} sign-in for tenant {} resolved user {}", flow.getProvider(), flow.getTenantId(), userId);
            return app ? props.appReturn("pase=" + pass) : origin + "/bff/sso/finish?pase=" + pass;
        } catch (SsoFailure e) {
            log.info("sso {} sign-in for tenant {} ended in {} ({})", flow.getProvider(), flow.getTenantId(), e.code(), e.getMessage());
            return app ? props.appReturn("error=" + e.code()) : loginWithError(origin, flow.getNextPath(), e.code());
        } catch (RuntimeException e) {
            log.error("sso {} sign-in for tenant {} failed unexpectedly: {}", flow.getProvider(), flow.getTenantId(), e.getClass().getName());
            return app ? props.appReturn("error=failed") : loginWithError(origin, flow.getNextPath(), "failed");
        }
    }

    /**
     * Function: returnOrigin
     *
     * Origin (scheme, host and port, if applicable) of the return: the host stored in the flow if it is still a verified host of that
     * institution (a custom domain may have stopped being one during the flow's 10 minutes); otherwise, its primary host. {@code null} if the
     * institution no longer exists or the query fails (the Worker then sends to the landing page with the generic notice).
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
     * From the consumed flow to the account that signs in; throws {@link SsoFailure} with the notice for the person.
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
        // The institution may have disabled the provider (or the platform withdrawn its credentials) while the person was at it.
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

    // ------------------------------------------------------------------ 3. redemption, at the institution

    /**
     * Function: exchange
     *
     * Redeems the pass for the usual session tokens at the institution in context. The pass is spent on the first attempt from this
     * institution even if the binding does not match. Invalid, used, expired, from another institution, with another binding or for an account that
     * is no longer active -> {@code INVALID_CREDENTIALS} (401). If it succeeds, it records the account's last sign-in.
     *
     * Parameters:
     *
     *    pase      - Pass received on the return.
     *    binding   - Browser binding ({@code av_sso} cookie).
     *    userAgent - Client user agent.
     *    ip        - Client IP.
     *
     * Returns:
     *
     *    The session token pair.
     *
     * Throws:
     *
     *    DomainException with {@code INVALID_CREDENTIALS} in the cases described.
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
        accounts.touchLastLogin(user.id());   // the sign-in counts here (spec §5.4); it does not touch the password-attempt lockout
        return tokens.issueUserTokens(user.id(), user.locale(), userAgent, ip);
    }

    private static DomainException invalidPass(String reason) {
        log.warn("sso pass rejected: {}", reason);
        return new DomainException(ErrorCode.INVALID_CREDENTIALS);
    }

    // ------------------------------------------------------------------ helpers

    private static DomainException unavailable(String ssoError) {
        return new DomainException(ErrorCode.VALIDATION).withProperty("errors", List.of(Map.of("field", "provider", "reason", ssoError)));
    }

    /**
     * Function: returnHost
     *
     * The request's host, normalized the way {@code TenantContextFilter} does it (lowercase, no port or trailing dot). It is
     * checked that it still resolves to this institution; if not (it should not happen), it returns to its primary host.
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
     *    raw - Raw host.
     *
     * Returns:
     *
     *    The host in lowercase, without port or trailing dots; empty if it is null or a literal IPv6.
     */
    static String normalizeHost(String raw) {
        if (raw == null) return "";
        String h = raw.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[")) return "";   // literal IPv6: it is never an institution's host
        int colon = h.indexOf(':');
        if (colon >= 0) h = h.substring(0, colon);
        int end = h.length();
        while (end > 0 && h.charAt(end - 1) == '.') end--;
        return h.substring(0, end);
    }

    /**
     * Function: sanitizeNext
     *
     * Only a relative path of the institution itself ({@code /…}); anything else is discarded ({@code null}): {@code //host},
     * {@code /\host}, schemes, spaces or control characters (the browser strips tabs and line breaks and {@code /\t/evil} would be
     * {@code //evil}), and values longer than {@value #MAX_NEXT} characters. Prevents open redirects.
     *
     * Parameters:
     *
     *    next - Path requested by the client.
     *
     * Returns:
     *
     *    The same path if it is safe; null otherwise.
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

    /** PKCE S256: unpadded base64url of the verifier's SHA-256. */
    private static String challenge(String verifier) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
