package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

/** Validación de dominio (espejo de la del frontend). Lo que no cumple ⇒ 422 con un código propio. */
final class EventRules {
    static final int MIN_MINUTES = 30, MAX_MINUTES = 1440, TITLE_MAX = 200, DESCRIPTION_MAX = 5000, URL_MAX = 512, ADDRESS_MAX = 300;
    static final Duration PAST_LIMIT = Duration.ofDays(365), FUTURE_LIMIT = Duration.ofDays(730);
    private EventRules() { }

    static void requireWindow(Instant startsAt, Instant now) {
        if (startsAt == null || startsAt.isBefore(now.minus(PAST_LIMIT)) || startsAt.isAfter(now.plus(FUTURE_LIMIT))) throw new DomainException(ErrorCode.EVENT_INVALID_WINDOW);
    }
    static void requireDuration(int minutes) {
        if (minutes < MIN_MINUTES || minutes > MAX_MINUTES) throw new DomainException(ErrorCode.EVENT_INVALID_WINDOW);
    }
    /** Solo zonas IANA: {@code Z}, {@code GMT+5} o {@code UTC+05:00} los acepta java.time pero no Intl del navegador. */
    static String requireZone(String tz) {
        if (tz == null || tz.length() > 64 || !ZoneId.getAvailableZoneIds().contains(tz)) throw new DomainException(ErrorCode.EVENT_TIMEZONE_INVALID);
        return tz;
    }
    /** ONLINE exige `https://` en minúsculas con host; IN_PERSON exige dirección. Devuelve {url, address} con el otro campo nulo. */
    static String[] requireLocation(String kind, String url, String address) {
        if ("ONLINE".equals(kind)) {
            if (url == null || url.isBlank()) throw new DomainException(ErrorCode.EVENT_LOCATION_REQUIRED);
            String raw = url.trim();
            if (raw.length() > URL_MAX || !raw.startsWith("https://")) throw new DomainException(ErrorCode.EVENT_LOCATION_INVALID);
            try {
                URI u = URI.create(raw);
                if (u.getHost() == null || u.getHost().isBlank()) throw new DomainException(ErrorCode.EVENT_LOCATION_INVALID);
            } catch (IllegalArgumentException e) { throw new DomainException(ErrorCode.EVENT_LOCATION_INVALID); }
            return new String[] { raw, null };
        }
        if ("IN_PERSON".equals(kind)) {
            if (address == null || address.isBlank() || address.trim().length() > ADDRESS_MAX) throw new DomainException(ErrorCode.EVENT_LOCATION_REQUIRED);
            return new String[] { null, address.trim() };
        }
        throw new DomainException(ErrorCode.EVENT_LOCATION_INVALID);
    }
    static final String REALTIMEKIT = "REALTIMEKIT", NEXORA = "NEXORA", PLATFORM = "PLATFORM";
    /**
     * Function: requireMeetingProvider
     *
     * Validates the requested platform-meeting provider. {@code PLATFORM} is not a provider but "the institution's current one": the
     * caller resolves it (see {@code EventService}).
     *
     * Parameters:
     *
     *    provider     - Requested value; null or empty = no platform meeting.
     *    locationKind - Event location kind; a platform meeting needs {@code ONLINE}.
     *
     * Returns:
     *
     *    Null (no meeting), or the value as given: {@code REALTIMEKIT}, {@code NEXORA} or {@code PLATFORM}.
     *
     * Throws:
     *
     *    DomainException with {@code EVENT_LOCATION_INVALID} (422) for any other value or a non-online event.
     */
    static String requireMeetingProvider(String provider, String locationKind) {
        if (provider == null || provider.isEmpty()) return null;
        boolean known = REALTIMEKIT.equals(provider) || NEXORA.equals(provider) || PLATFORM.equals(provider);
        if (!known || !"ONLINE".equals(locationKind)) throw new DomainException(ErrorCode.EVENT_LOCATION_INVALID);
        return provider;
    }
    static String requireTitle(String t) {
        if (t == null || t.isBlank() || t.trim().length() > TITLE_MAX || t.contains("\n") || t.contains("\r")) throw new DomainException(ErrorCode.VALIDATION);
        return t.trim();
    }
    static String description(String d) {
        String v = d == null ? "" : d.strip();
        if (v.length() > DESCRIPTION_MAX) throw new DomainException(ErrorCode.VALIDATION);
        return v;
    }
}
