package cloud.aulasvirtuales.lms.auth.internal;

import cloud.aulasvirtuales.lms.auth.internal.domain.RefreshToken;
import cloud.aulasvirtuales.lms.auth.internal.repo.RefreshTokenRepository;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: TokenService
 *
 * Emite, rota y revoca las credenciales de sesión. El access token es un JWT RS256 de vida corta con las claims {@code tid} (institución),
 * {@code kind} ({@code user} o {@code platform}) y {@code locale}. El refresh token es opaco (32 bytes aleatorios en Base64 URL); en base
 * solo se guarda su SHA-256, agrupado en una "familia" por inicio de sesión. Cada refresh rota el token: el anterior queda revocado y
 * enlazado a su reemplazo, y presentar uno ya revocado se toma por robo y revoca toda la familia (con una ventana de gracia para carreras
 * legítimas, ver {@link #refresh(String, String, String)}).
 */
@Service
public class TokenService {

    /**
     * Class: TokenPair
     *
     * Par de credenciales entregado al cliente.
     *
     * Parameters:
     *
     *    accessToken      - JWT de acceso.
     *    refreshToken     - Token de refresco en claro (solo se devuelve aquí; no se puede recuperar después).
     *    expiresInSeconds - Vida del access token en segundos.
     */
    public record TokenPair(String accessToken, String refreshToken, long expiresInSeconds) { }

    private final JwtKeys keys;
    private final AuthProperties props;
    private final RefreshTokenRepository refreshTokens;
    private final UserAccounts accounts;
    private final SecureRandom random = new SecureRandom();

    public TokenService(JwtKeys keys, AuthProperties props, RefreshTokenRepository refreshTokens, UserAccounts accounts) {
        this.keys = keys;
        this.props = props;
        this.refreshTokens = refreshTokens;
        this.accounts = accounts;
    }

    /**
     * Function: issueUserTokens
     *
     * Abre una sesión nueva (familia nueva de refresh tokens) para un usuario de la institución actual.
     *
     * Parameters:
     *
     *    userId    - Usuario autenticado.
     *    locale    - Idioma que viajará en el token.
     *    userAgent - Agente de usuario, truncado a 300 caracteres al guardarlo.
     *    ip        - IP del cliente, truncada a 64 caracteres.
     *
     * Returns:
     *
     *    El par de tokens.
     *
     * Throws:
     *
     *    DomainException con {@code TOKEN_INVALID} si el contexto es de plataforma (no hay institución).
     */
    @Transactional
    public TokenPair issueUserTokens(UUID userId, String locale, String userAgent, String ip) {
        return issue(userId, locale, UUID.randomUUID(), userAgent, ip);
    }

    /**
     * Function: issuePlatformToken
     *
     * Parameters:
     *
     *    platformUserId - Administrador de plataforma.
     *
     * Returns:
     *
     *    Un access token de plataforma (claim {@code tid} igual a {@code TenantContext.PLATFORM}), sin refresh token y con su propia
     *    duración ({@code platformTokenTtl}).
     */
    public String issuePlatformToken(UUID platformUserId) {
        return accessToken(platformUserId, TenantContext.PLATFORM, "platform", "es", props.platformTokenTtl());
    }

    /**
     * Function: refresh
     *
     * Rota un refresh token y emite un par nuevo en la misma familia.
     *
     * noRollbackFor: al detectar reutilización (o perder la carrera del claim) la revocación de la familia debe
     * confirmarse aunque se lance TOKEN_INVALID. Las demás rutas que lanzan tras el claim lo dejan revocado a propósito.
     *
     * Ventana de gracia (app.auth.refresh-reuse-grace): si el token presentado se rotó hace menos de ese tiempo, es
     * casi seguro una carrera legítima (dos pestañas, prefetch, temporizador vencido) y no un robo: se responde
     * TOKEN_INVALID sin revocar la familia, para que el ganador conserve el par nuevo.
     *
     * Parameters:
     *
     *    rawRefresh - Refresh token en claro.
     *    userAgent  - Agente de usuario del cliente.
     *    ip         - IP del cliente.
     *
     * Returns:
     *
     *    El par de tokens nuevo.
     *
     * Throws:
     *
     *    DomainException con {@code TOKEN_INVALID} si el token no existe, está revocado o reutilizado, caducó o su cuenta ya no está activa.
     */
    @Transactional(noRollbackFor = DomainException.class)
    public TokenPair refresh(String rawRefresh, String userAgent, String ip) {
        RefreshToken current = refreshTokens.findByTokenHash(hash(rawRefresh))
                .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        Instant now = Instant.now();
        if (current.isRevoked()) {                       // reutilización → robo probable → revocar toda la familia
            rejectReuse(current, now);
        }
        if (refreshTokens.claim(current.getId(), now) == 0) {   // perdió la carrera con otro refresh
            rejectReuse(current, now);
        }
        if (current.isExpired(now)) throw new DomainException(ErrorCode.TOKEN_INVALID);
        UserAccount user = accounts.findById(current.getUserId()).orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        if (user.status() != UserAccount.UserStatusView.ACTIVE) throw new DomainException(ErrorCode.TOKEN_INVALID);
        TokenPair pair = issue(user.id(), user.locale(), current.getFamilyId(), userAgent, ip);
        UUID replacement = refreshTokens.findByTokenHash(hash(pair.refreshToken())).orElseThrow().getId();
        refreshTokens.markReplaced(current.getId(), replacement);
        return pair;
    }

    /**
     * Function: rejectReuse
     *
     * Siempre lanza TOKEN_INVALID; revoca la familia salvo que la rotación sea más reciente que la gracia.
     */
    private void rejectReuse(RefreshToken current, Instant now) {
        Instant rotatedAt = refreshTokens.findRotatedAt(current.getId()).orElse(null);
        // Dos hilos toman `now` en momentos distintos: si el ganador selló la rotación después del `now` del perdedor la diferencia sale
        // negativa. Cuenta como «ahora mismo» (0), no como «antes de la gracia»: con gracia 0 nunca hay gracia y se revoca siempre.
        Duration sinceRotation = rotatedAt == null ? null : Duration.between(rotatedAt, now).isNegative() ? Duration.ZERO : Duration.between(rotatedAt, now);
        boolean withinGrace = sinceRotation != null && sinceRotation.compareTo(props.refreshReuseGrace()) < 0;
        if (!withinGrace) refreshTokens.revokeFamily(current.getFamilyId(), now);
        throw new DomainException(ErrorCode.TOKEN_INVALID);
    }

    /**
     * Function: revoke
     *
     * Revoca un refresh token (cierre de sesión). Si no existe no hace nada.
     *
     * Parameters:
     *
     *    rawRefresh - Refresh token en claro.
     */
    @Transactional
    public void revoke(String rawRefresh) {
        refreshTokens.findByTokenHash(hash(rawRefresh)).ifPresent(t -> t.revoke(null));
    }

    /**
     * Function: revokeAllForUser
     *
     * Revoca todas las sesiones (todas las familias) del usuario; se usa al cambiar o restablecer la contraseña.
     *
     * Parameters:
     *
     *    userId - Usuario cuyas sesiones se cierran.
     */
    @Transactional
    public void revokeAllForUser(UUID userId) {
        refreshTokens.revokeAllForUser(userId, Instant.now());
    }

    private TokenPair issue(UUID userId, String locale, UUID family, String userAgent, String ip) {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.TOKEN_INVALID);
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        refreshTokens.save(new RefreshToken(userId, hash(raw), family, Instant.now().plus(props.refreshTokenTtl()),
                truncate(userAgent, 300), truncate(ip, 64)));
        String access = accessToken(userId, TenantContext.require(), "user", locale, props.accessTokenTtl());
        return new TokenPair(access, raw, props.accessTokenTtl().toSeconds());
    }

    private String accessToken(UUID subject, UUID tenantId, String kind, String locale, Duration ttl) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(props.issuer())
                .subject(subject.toString())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .id(UUID.randomUUID().toString())
                .claim("tid", tenantId.toString())
                .claim("kind", kind)
                .claim("locale", locale == null ? "es" : locale)
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keys.keyId()).build();
        return keys.encoder().encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    /**
     * Function: hash
     *
     * Parameters:
     *
     *    raw - Token en claro.
     *
     * Returns:
     *
     *    SHA-256 en hexadecimal; es lo único que se guarda de un token (de refresco, de recuperación o de confirmación).
     */
    public static String hash(String raw) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String truncate(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
