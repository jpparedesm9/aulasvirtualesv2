package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/** Enlaces externos: solo http(s) con host, sin credenciales y ≤ 2048 caracteres (nada de javascript:, data:, etc.). */
final class LinkPolicy {
    static final int MAX_LENGTH = 2048;

    private LinkPolicy() { }

    static URI require(String raw) {
        if (raw == null) throw invalid("");
        String s = raw.strip();
        if (s.isEmpty() || s.length() > MAX_LENGTH) throw invalid(s);
        URI u;
        try {
            u = new URI(s);
        } catch (URISyntaxException e) {
            throw invalid(s);
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!(scheme.equals("http") || scheme.equals("https")) || u.getHost() == null || u.getRawUserInfo() != null) throw invalid(s);
        return u;
    }

    private static DomainException invalid(String raw) {
        return new DomainException(ErrorCode.LINK_INVALID, raw.length() > 80 ? raw.substring(0, 80) + "…" : raw);
    }
}
