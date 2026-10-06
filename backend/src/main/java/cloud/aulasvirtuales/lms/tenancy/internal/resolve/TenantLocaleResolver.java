package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Locale;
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
        List<String> supported = lookup.current().map(t -> t.supportedLocales()).orElse(PLATFORM_LOCALES);
        String fallback = lookup.current().map(t -> t.defaultLocale()).orElse("es");

        String fromPrincipal = AuthenticatedPrincipal.find().map(AuthenticatedPrincipal::locale).orElse(null);
        if (fromPrincipal != null && supported.contains(fromPrincipal)) return Locale.forLanguageTag(fromPrincipal);

        if (request.getHeader("Accept-Language") != null) {
            for (Locale.LanguageRange range : Locale.LanguageRange.parse(request.getHeader("Accept-Language"))) {
                String lang = Locale.forLanguageTag(range.getRange()).getLanguage();
                if (supported.contains(lang)) return Locale.forLanguageTag(lang);
            }
        }
        return Locale.forLanguageTag(fallback);
    }

    @Override
    public void setLocale(HttpServletRequest request, HttpServletResponse response, Locale locale) {
        throw new UnsupportedOperationException("Locale is derived from user, header and tenant");
    }
}
