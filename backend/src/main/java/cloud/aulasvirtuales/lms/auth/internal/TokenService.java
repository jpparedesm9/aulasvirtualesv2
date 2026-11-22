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
 * Issues, rotates and revokes the session credentials. The access token is a short-lived RS256 JWT with the claims {@code tid} (institution),
 * {@code kind} ({@code user} or {@code platform}) and {@code locale}. The refresh token is opaque (32 random bytes in Base64 URL); only its
 * SHA-256 is stored in the database, grouped into a "family" per sign-in. Each refresh rotates the token: the previous one is revoked and
 * linked to its replacement, and presenting one that is already revoked is taken as theft and revokes the whole family (with a grace window
 * for legitimate races, see {@link #refresh(String, String, String)}).
 */
@Service
public class TokenService {

    /**
     * Class: TokenPair
     *
     * Pair of credentials handed to the client.
     *
     * Parameters:
     *
     *    accessToken      - Access JWT.
     *    refreshToken     - Refresh token in the clear (only returned here; it cannot be recovered afterwards).
     *    expiresInSeconds - Lifetime of the access token in seconds.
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
     * Opens a new session (a new family of refresh tokens) for a user of the current institution.
     *
     * Parameters:
     *
     *    userId    - Authenticated user.
     *    locale    - Language that will travel in the token.
     *    userAgent - User agent, truncated to 300 characters when stored.
     *    ip        - Client IP, truncated to 64 characters.
     *
     * Returns:
     *
     *    The token pair.
     *
     * Throws:
     *
     *    DomainException with {@code TOKEN_INVALID} if the context is the platform one (there is no institution).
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
     *    platformUserId - Platform administrator.
     *
     * Returns:
     *
     *    A platform access token (claim {@code tid} equal to {@code TenantContext.PLATFORM}), with no refresh token and with its own
     *    duration ({@code platformTokenTtl}).
     */
    public String issuePlatformToken(UUID platformUserId) {
        return accessToken(platformUserId, TenantContext.PLATFORM, "platform", "es", props.platformTokenTtl());
    }

    /**
     * Function: refresh
     *
     * Rotates a refresh token and issues a new pair in the same family.
     *
     * noRollbackFor: when reuse is detected (or the claim race is lost) the family revocation must be
     * committed even though TOKEN_INVALID is thrown. The other paths that throw after the claim leave it revoked on purpose.
     *
     * Grace window (app.auth.refresh-reuse-grace): if the presented token was rotated less than that time ago, it is
     * almost certainly a legitimate race (two tabs, prefetch, expired timer) and not theft: TOKEN_INVALID is answered
     * without revoking the family, so that the winner keeps the new pair.
     *
     * Parameters:
     *
     *    rawRefresh - Refresh token in the clear.
     *    userAgent  - Client user agent.
     *    ip         - Client IP.
     *
     * Returns:
     *
     *    The new token pair.
     *
     * Throws:
     *
     *    DomainException with {@code TOKEN_INVALID} if the token does not exist, is revoked or reused, expired or its account is no longer active.
     */
    @Transactional(noRollbackFor = DomainException.class)
    public TokenPair refresh(String rawRefresh, String userAgent, String ip) {
        RefreshToken current = refreshTokens.findByTokenHash(hash(rawRefresh))
                .orElseThrow(() -> new DomainException(ErrorCode.TOKEN_INVALID));
        Instant now = Instant.now();
        if (current.isRevoked()) {                       // reuse -> probable theft -> revoke the whole family
            rejectReuse(current, now);
        }
        if (refreshTokens.claim(current.getId(), now) == 0) {   // lost the race against another refresh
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
     * Always throws TOKEN_INVALID; revokes the family unless the rotation is more recent than the grace.
     */
    private void rejectReuse(RefreshToken current, Instant now) {
        Instant rotatedAt = refreshTokens.findRotatedAt(current.getId()).orElse(null);
        // Two threads take `now` at different moments: if the winner stamped the rotation after the loser's `now` the difference comes out
        // negative. It counts as "right now" (0), not as "before the grace": with grace 0 there is never grace and it always revokes.
        Duration sinceRotation = rotatedAt == null ? null : Duration.between(rotatedAt, now).isNegative() ? Duration.ZERO : Duration.between(rotatedAt, now);
        boolean withinGrace = sinceRotation != null && sinceRotation.compareTo(props.refreshReuseGrace()) < 0;
        if (!withinGrace) refreshTokens.revokeFamily(current.getFamilyId(), now);
        throw new DomainException(ErrorCode.TOKEN_INVALID);
    }

    /**
     * Function: revoke
     *
     * Revokes a refresh token (sign-out). If it does not exist it does nothing.
     *
     * Parameters:
     *
     *    rawRefresh - Refresh token in the clear.
     */
    @Transactional
    public void revoke(String rawRefresh) {
        refreshTokens.findByTokenHash(hash(rawRefresh)).ifPresent(t -> t.revoke(null));
    }

    /**
     * Function: revokeAllForUser
     *
     * Revokes all the user's sessions (all families); used when changing or resetting the password.
     *
     * Parameters:
     *
     *    userId - User whose sessions are closed.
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
     *    raw - Token in the clear.
     *
     * Returns:
     *
     *    SHA-256 in hexadecimal; it is the only thing stored of a token (refresh, recovery or confirmation).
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
