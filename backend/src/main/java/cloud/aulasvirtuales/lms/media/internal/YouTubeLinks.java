package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Extrae el id de un enlace de YouTube aceptando solo los hosts oficiales (spec §5). */
final class YouTubeLinks {

    private static final Set<String> HOSTS = Set.of("youtube.com", "www.youtube.com", "m.youtube.com");
    private static final List<String> PATH_PREFIXES = List.of("/embed/", "/shorts/", "/live/", "/v/");
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");

    private YouTubeLinks() { }

    static Optional<YouTubeLink> parse(String raw) {
        if (raw == null) return Optional.empty();
        String s = raw.strip();
        if (s.isEmpty() || s.length() > 2048) return Optional.empty();
        URI u;
        try {
            u = new URI(s);
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) return Optional.empty();
        if (u.getHost() == null || u.getRawUserInfo() != null || u.getPort() != -1) return Optional.empty();
        String host = u.getHost().toLowerCase(Locale.ROOT);
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        String id = null;
        if (host.equals("youtu.be")) {
            id = firstSegment(path);
        } else if (HOSTS.contains(host)) {
            if (path.equals("/watch")) {
                id = queryParam(u.getRawQuery(), "v");
            } else {
                for (String prefix : PATH_PREFIXES) {
                    if (path.startsWith(prefix)) id = firstSegment(path.substring(prefix.length() - 1));
                }
            }
        }
        return id != null && ID.matcher(id).matches() ? Optional.of(new YouTubeLink(id)) : Optional.empty();
    }

    /** "/abc/def" → "abc"; "/" → null. */
    private static String firstSegment(String path) {
        if (path == null || path.length() < 2) return null;
        int end = path.indexOf('/', 1);
        return end < 0 ? path.substring(1) : path.substring(1, end);
    }

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null) return null;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(name)) return pair.substring(eq + 1);
        }
        return null;
    }
}
