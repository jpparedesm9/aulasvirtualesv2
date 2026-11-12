package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

/**
 * Lo que sale de un ID token válido. provider: {@code google} o {@code microsoft}. subject: identificador estable en el proveedor
 * (Google {@code sub}; Microsoft {@code tid:oid}). email: verificado según spec §6, en minúsculas. managed: cuenta administrada por
 * una organización (Google con {@code hd}; Microsoft de organización, no personal). hostedDomain: {@code hd} de Google o {@code null}.
 * name: nombre que da el proveedor o {@code null}.
 */
public record VerifiedIdentity(String provider, String subject, String email, boolean managed, String hostedDomain, String name) {

    /** {@code maria@colegio.edu.ec} → {@code m***@colegio.edu.ec}: lo único que puede ir a un registro. */
    public static String mask(String email) {
        if (email == null) return null;
        int at = email.lastIndexOf('@');
        if (at <= 0) return "***";
        return email.charAt(0) + "***" + email.substring(at);
    }

    @Override
    public String toString() {
        return "VerifiedIdentity[provider=" + provider + ", subject=" + subject + ", email=" + mask(email) + ", managed=" + managed
                + ", hostedDomain=" + hostedDomain + "]";
    }
}
