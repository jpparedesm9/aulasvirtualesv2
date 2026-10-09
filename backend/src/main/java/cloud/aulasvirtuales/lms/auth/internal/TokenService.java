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

@Service
public class TokenService {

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

    @Transactional
    public TokenPair issueUserTokens(UUID userId, String locale, String userAgent, String ip) {
        return issue(userId, locale, UUID.randomUUID(), userAgent, ip);
    }

    public String issuePlatformToken(UUID platformUserId) {
        return accessToken(platformUserId, TenantContext.PLATFORM, "platform", "es", props.platformTokenTtl());
    }

    /**
     * noRollbackFor: al detectar reutilización (o perder la carrera del claim) la revocación de la familia debe
     * confirmarse aunque se lance TOKEN_INVALID. Las demás rutas que lanzan tras el claim lo dejan revocado a propósito.
     *
     * Ventana de gracia (app.auth.refresh-reuse-grace): si el token presentado se rotó hace menos de ese tiempo, es
     * casi seguro una carrera legítima (dos pestañas, prefetch, temporizador vencido) y no un robo: se responde
     * TOKEN_INVALID sin revocar la familia, para que el ganador conserve el par nuevo.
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

    /** Siempre lanza TOKEN_INVALID; revoca la familia salvo que la rotación sea más reciente que la gracia. */
    private void rejectReuse(RefreshToken current, Instant now) {
        Instant rotatedAt = refreshTokens.findRotatedAt(current.getId()).orElse(null);
        // Dos hilos toman `now` en momentos distintos: si el ganador selló la rotación después del `now` del perdedor la diferencia sale
        // negativa. Cuenta como «ahora mismo» (0), no como «antes de la gracia»: con gracia 0 nunca hay gracia y se revoca siempre.
        Duration sinceRotation = rotatedAt == null ? null : Duration.between(rotatedAt, now).isNegative() ? Duration.ZERO : Duration.between(rotatedAt, now);
        boolean withinGrace = sinceRotation != null && sinceRotation.compareTo(props.refreshReuseGrace()) < 0;
        if (!withinGrace) refreshTokens.revokeFamily(current.getFamilyId(), now);
        throw new DomainException(ErrorCode.TOKEN_INVALID);
    }

    @Transactional
    public void revoke(String rawRefresh) {
        refreshTokens.findByTokenHash(hash(rawRefresh)).ifPresent(t -> t.revoke(null));
    }

    /** Revoca todas las sesiones (todas las familias) del usuario; se usa al cambiar o restablecer la contraseña. */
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
