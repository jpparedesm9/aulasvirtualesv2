package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import com.nimbusds.jwt.JWTClaimsSet;
import java.util.Locale;

/**
 * Class: IdentityRules
 *
 * Qué identidad y qué correo se aceptan de un ID token ya validado (firma, emisor, audiencia, fechas y nonce), según spec §6.
 * Ningún mensaje lleva el correo.
 */
public final class IdentityRules {

    /** {@code tid} de las cuentas personales de Microsoft (outlook.com, hotmail.com, live.com…). */
    public static final String MICROSOFT_PERSONAL_TENANT = "9188040d-6c67-4c5b-b112-36a304b66dad";

    private static final int MAX_EMAIL = 320;

    private IdentityRules() { }

    /**
     * Function: identityFor
     *
     * La identidad completa: identificador estable, correo verificado, si la cuenta es administrada, {@code hd} y nombre. El
     * identificador estable es el {@code sub} en Google y {@code tid:oid} en Microsoft; la cuenta de Microsoft es administrada salvo que
     * sea de una cuenta personal.
     *
     * Parameters:
     *
     *    provider - Proveedor ({@code google} o {@code microsoft}).
     *    claims   - Claims del ID token ya validado.
     *
     * Returns:
     *
     *    La identidad verificada.
     *
     * Throws:
     *
     *    SsoFailure si falta el identificador, el correo o el {@code tid}, o el correo no está verificado.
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
     * El correo verificado, recortado y en minúsculas. Google: {@code email} solo si {@code email_verified} es {@code true}.
     * Microsoft de organización: {@code email} solo si {@code xms_edov} es verdadero, si no {@code preferred_username} (el UPN,
     * siempre de un dominio verificado del tenant). Microsoft personal: {@code email} o, si falta, {@code preferred_username}.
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

    /** {@code xms_edov} llega como booleano; se aceptan también {@code "true"} y {@code "1"} (no da más que el UPN de reserva). */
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
