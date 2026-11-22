package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import com.nimbusds.jwt.JWTClaimsSet;
import java.util.Locale;

/**
 * Class: IdentityRules
 *
 * Which identity and which email are accepted from an already validated ID token (signature, issuer, audience, dates and nonce), per spec §6.
 * No message carries the email.
 */
public final class IdentityRules {

    /** {@code tid} of Microsoft personal accounts (outlook.com, hotmail.com, live.com…). */
    public static final String MICROSOFT_PERSONAL_TENANT = "9188040d-6c67-4c5b-b112-36a304b66dad";

    private static final int MAX_EMAIL = 320;

    private IdentityRules() { }

    /**
     * Function: identityFor
     *
     * The complete identity: stable identifier, verified email, whether the account is managed, {@code hd} and name. The stable
     * identifier is the {@code sub} in Google and {@code tid:oid} in Microsoft; the Microsoft account is managed unless it
     * is a personal account.
     *
     * Parameters:
     *
     *    provider - Provider ({@code google} or {@code microsoft}).
     *    claims   - Claims of the already validated ID token.
     *
     * Returns:
     *
     *    The verified identity.
     *
     * Throws:
     *
     *    SsoFailure if the identifier, the email or the {@code tid} is missing, or the email is not verified.
     */
    public static VerifiedIdentity identityFor(String provider, JWTClaimsSet claims) {
        String email = emailFor(provider, claims);
        String name = trimToNull(string(claims, "name"));
        if ("google".equals(provider)) {
            String sub = trimToNull(claims.getSubject());
            if (sub == null) throw SsoFailure.failed("google id token without sub");
            String hd = trimToNull(string(claims, "hd"));
            hd = hd == null ? null : hd.toLowerCase(Locale.ROOT);
            return new VerifiedIdentity(provider, sub, email, hd != null, hd, name);
        }
        String tid = tid(claims), oid = trimToNull(string(claims, "oid"));
        if (oid == null) throw SsoFailure.failed("microsoft id token without oid");
        return new VerifiedIdentity(provider, tid + ":" + oid, email, !isPersonal(tid), null, name);
    }

    /**
     * Function: emailFor
     *
     * The verified email, trimmed and lowercased. Google: {@code email} only if {@code email_verified} is {@code true}.
     * Microsoft organizational: {@code email} only if {@code xms_edov} is true, otherwise {@code preferred_username} (the UPN,
     * always from a verified domain of the tenant). Microsoft personal: {@code email} or, if missing, {@code preferred_username}.
     */
    public static String emailFor(String provider, JWTClaimsSet claims) {
        String raw;
        if ("google".equals(provider)) {
            if (!Boolean.TRUE.equals(claims.getClaim("email_verified"))) throw SsoFailure.failed("google email not verified");
            raw = string(claims, "email");
        } else if ("microsoft".equals(provider)) {
            String tid = tid(claims);
            String email = trimToNull(string(claims, "email")), upn = trimToNull(string(claims, "preferred_username"));
            if (isPersonal(tid)) raw = email != null ? email : upn;
            else raw = email != null && isTrue(claims.getClaim("xms_edov")) ? email : upn;
        } else {
            throw SsoFailure.failed("unknown provider");
        }
        String email = normalize(raw);
        if (email == null) throw SsoFailure.failed(provider + " id token without a usable email");
        return email;
    }

    private static String tid(JWTClaimsSet claims) {
        String tid = trimToNull(string(claims, "tid"));
        if (tid == null) throw SsoFailure.failed("microsoft id token without tid");
        return tid.toLowerCase(Locale.ROOT);
    }

    private static boolean isPersonal(String tid) { return MICROSOFT_PERSONAL_TENANT.equals(tid); }

    /** {@code xms_edov} arrives as a boolean; {@code "true"} and {@code "1"} are also accepted (it grants nothing beyond the fallback UPN). */
    private static boolean isTrue(Object v) { return Boolean.TRUE.equals(v) || "true".equals(v) || "1".equals(v); }

    private static String normalize(String raw) {
        if (raw == null) return null;
        String e = raw.trim().toLowerCase(Locale.ROOT);
        if (e.isEmpty() || e.length() > MAX_EMAIL || e.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) return null;
        int at = e.lastIndexOf('@');
        if (at <= 0 || at == e.length() - 1) return null;
        String domain = e.substring(at + 1);
        if (!domain.contains(".") || domain.startsWith(".") || domain.endsWith(".")) return null;
        return e;
    }

    private static String string(JWTClaimsSet claims, String name) {
        return claims.getClaim(name) instanceof String s ? s : null;
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
