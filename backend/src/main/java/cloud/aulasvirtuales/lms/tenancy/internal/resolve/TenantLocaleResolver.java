package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.LocaleResolver;

@Component("localeResolver")
public class TenantLocaleResolver implements LocaleResolver {

    private static final List<String> PLATFORM_LOCALES = List.of("es", "en");
    private final TenantLookup lookup;

    public TenantLocaleResolver(TenantLookup lookup) {
        this.lookup = lookup;
    }

    @Override
    public Locale resolveLocale(HttpServletRequest request) {
        Optional<TenantInfo> tenant = lookup.current();
        List<String> supported = tenant.map(TenantInfo::supportedLocales).orElse(PLATFORM_LOCALES);
        String fallback = tenant.map(TenantInfo::defaultLocale).orElse("es");

        String fromPrincipal = AuthenticatedPrincipal.find().map(AuthenticatedPrincipal::locale)
                .map(l -> Locale.forLanguageTag(l).getLanguage()).orElse(null);
        if (fromPrincipal != null && supported.contains(fromPrincipal)) return Locale.forLanguageTag(fromPrincipal);

        String header = request.getHeader("Accept-Language");
        if (header != null) {
            try {
                for (Locale.LanguageRange range : Locale.LanguageRange.parse(header)) {
                    String lang = Locale.forLanguageTag(range.getRange()).getLanguage();
                    if (supported.contains(lang)) return Locale.forLanguageTag(lang);
                }
            } catch (IllegalArgumentException malformed) {
                // cabecera inválida (p. ej. "en_US" o "en;q=abc"): se ignora y se usa el idioma por defecto
            }
        }
        return Locale.forLanguageTag(fallback);
    }

    @Override
    public void setLocale(HttpServletRequest request, HttpServletResponse response, Locale locale) {
        throw new UnsupportedOperationException("Locale is derived from user, header and tenant");
    }
}
