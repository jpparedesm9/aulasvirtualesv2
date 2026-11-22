package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import jakarta.validation.constraints.Size;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: Destinations
 *
 * Validates and normalizes a withdrawal's destination, computes the visible hint and serializes it for encryption (spec C §2 «Methods» and
 * «Bank details»). Errors name the field ({@code field}) and never the value.
 */
@Component
public class Destinations {

    /**
     * Class: Input
     *
     * Unvalidated body. Redacted {@link #toString()}: an accidental log of the DTO does not expose bank data.
     */
    public record Input(@Size(max = 254) String paypalEmail, @Size(max = 120) String holderName, @Size(max = 120) String bankName,
                        @Size(max = 8) String country, @Size(max = 16) String accountType, @Size(max = 64) String accountNumber,
                        @Size(max = 40) String documentId) {
        @Override
        public String toString() { return "Destinations.Input[redacted]"; }
    }

    private static final Pattern EMAIL = Pattern.compile(
            "^(?=.{3,254}$)[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\\.[A-Za-z]{2,}$");
    private static final Pattern COUNTRY = Pattern.compile("^[A-Z]{2}$");
    private static final Pattern ACCOUNT = Pattern.compile("^[A-Z0-9]{4,34}$");      // local number or IBAN (up to 34)
    private static final Pattern DOCUMENT = Pattern.compile("^[A-Za-z0-9.-]{3,40}$");
    private static final Set<String> ACCOUNT_TYPES = Set.of("CHECKING", "SAVINGS");

    private final ObjectMapper json;

    Destinations(ObjectMapper json) { this.json = json; }

    public Destination normalize(WithdrawalMethod method, Input in) {
        if (method == null) throw invalid("method");
        if (in == null) throw invalid("destination");
        if (method == WithdrawalMethod.PAYPAL) {
            String email = trim(in.paypalEmail());
            if (email == null || !EMAIL.matcher(email).matches()) throw invalid("destination.paypalEmail");
            return new Destination(method, email.toLowerCase(Locale.ROOT), null, null, null, null, null, null);
        }
        String holder = text(in.holderName(), "destination.holderName");
        String bank = text(in.bankName(), "destination.bankName");
        String country = trim(in.country());
        country = country == null ? null : country.toUpperCase(Locale.ROOT);
        if (country == null || !COUNTRY.matcher(country).matches()) throw invalid("destination.country");
        String type = trim(in.accountType());
        if (type == null || !ACCOUNT_TYPES.contains(type)) throw invalid("destination.accountType");
        String account = in.accountNumber() == null ? null : in.accountNumber().replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (account == null || !ACCOUNT.matcher(account).matches()) throw invalid("destination.accountNumber");
        String doc = trim(in.documentId());
        if (doc == null || !DOCUMENT.matcher(doc).matches()) throw invalid("destination.documentId");
        return new Destination(method, null, holder, bank, country, type, account, doc);
    }

    /**
     * Constant: HINT_MAX
     *
     * Cap of {@code withdrawal.destination_hint} (CHECK of V31).
     */
    static final int HINT_MAX = 80;

    /**
     * Function: hint
     *
     * «pa***@correo.com» or «···· 1234»: the only part of the destination the institution sees again. A valid address can reach 254
     * characters: if the hint does not fit in {@link #HINT_MAX}, the first letter, «…» and the end of the domain remain (F2).
     */
    public static String hint(Destination d) {
        if (d.method() == WithdrawalMethod.PAYPAL) {
            String e = d.paypalEmail();
            int at = e.indexOf('@');
            String hint = e.substring(0, Math.min(2, at)) + "***" + e.substring(at);
            if (hint.length() <= HINT_MAX) return hint;
            String domain = e.substring(at);   // «@domain»: here it is at least 76 long (the untrimmed hint exceeds 80)
            return e.charAt(0) + "…" + domain.substring(domain.length() - Math.min(domain.length(), HINT_MAX - 2));
        }
        String a = d.accountNumber();
        return "···· " + a.substring(a.length() - 4);
    }

    String toJson(Destination d) { return json.writeValueAsString(d); }

    Destination fromJson(String s) { return json.readValue(s, Destination.class); }

    private static String text(String v, String field) {
        String s = trim(v);
        if (s == null || s.length() < 2 || s.length() > 120 || s.chars().anyMatch(Character::isISOControl)) throw invalid(field);
        return s;
    }

    private static String trim(String v) {
        if (v == null) return null;
        String s = v.trim();
        return s.isEmpty() ? null : s;
    }

    private static DomainException invalid(String field) { return new DomainException(ErrorCode.VALIDATION).withProperty("field", field); }
}
