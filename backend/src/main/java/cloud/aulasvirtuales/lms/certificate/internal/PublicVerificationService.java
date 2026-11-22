package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.certificate.internal.IssuedStore.Verified;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.theming.ThemeAssets;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: PublicVerificationService
 *
 * Public verification of a certificate (spec front C §7): no session, in the host's institution (also when suspended, §10). What is
 * shown comes from the snapshot; the national ID (cédula), only if the template printed it and masked; never the revocation reason. A
 * code that does not exist and one from another institution are the same thing: empty.
 */
@Service
public class PublicVerificationService {

    /** The institution that issued it, with its current logo (null if it has none). */
    public record Institution(String name, String logoUrl) { }

    /**
     * What the verifier sees. {@code status}: {@code VALID} or {@code REVOKED}; {@code nationalIdMasked}: {@code "•••••• 5678"} or null;
     * {@code hours}, {@code start} and {@code end}: null if the template did not print them; {@code revokedAt}: null if it is still valid.
     * {@code issuedOn} and {@code revokedOn}: those instants as a day in the platform's zone ({@code app.certificate.zone}), the one printed on the PDF.
     */
    public record Verification(String status, CertificateType type, String participantName, String nationalIdMasked, String courseName,
                               BigDecimal hours, LocalDate start, LocalDate end, Instant issuedAt, LocalDate issuedOn, Instant revokedAt, LocalDate revokedOn, String code,
                               Institution institution) { }

    static final String MASK = "••••••";
    /** Anything longer than this cannot be a code (12 characters, with plenty of room for separators and spaces): it is not even normalised. */
    private static final int MAX_TYPED = 64;
    private static final int CODE_LENGTH = 12;

    private final IssuedStore store;
    private final TenantLookup tenants;
    private final ThemeAssets theme;
    private final Assets assets;
    private final ZoneId zone;

    PublicVerificationService(IssuedStore store, TenantLookup tenants, ThemeAssets theme, Assets assets, CertificateProperties props) {
        this.zone = props.zoneId();
        this.store = store;
        this.tenants = tenants;
        this.theme = theme;
        this.assets = assets;
    }

    /** The certificate with that code in the current institution, as the verifier sees it; empty if it does not exist there. */
    @Transactional(readOnly = true)
    public Optional<Verification> verify(String typed) {
        return find(typed).map(c -> {
            TenantInfo tenant = tenants.require();
            String logo = theme.logoAssetId().flatMap(assets::publicUrl).orElse(null);
            return new Verification(c.status(), c.type(), c.participantName(), mask(c.nationalId()), c.courseName(), c.hours(), c.start(),
                    c.end(), c.issuedAt(), day(c.issuedAt()), c.revokedAt(), day(c.revokedAt()), c.code(), new Institution(tenant.name(), logo));
        });
    }

    private LocalDate day(Instant at) { return at == null ? null : LocalDate.ofInstant(at, zone); }

    /** The PDF of a valid certificate with that code in the current institution; empty if it does not exist, is revoked or has no PDF. */
    @Transactional(readOnly = true)
    public Optional<Pdf> validPdf(String typed) {
        return find(typed).filter(c -> "VALID".equals(c.status()) && c.pdfAssetId() != null)
                .map(c -> new Pdf(c.code(), read(c.pdfAssetId())));
    }

    /** The PDF bytes and the code the file is named with. */
    public record Pdf(String code, byte[] content) { }

    private Optional<Verified> find(String typed) {
        Optional<UUID> tenant = TenantContext.current();
        if (tenant.isEmpty() || TenantContext.PLATFORM.equals(tenant.get())) return Optional.empty();
        return canonical(typed).flatMap(store::verified);
    }

    /**
     * What was typed brought to the stored format ({@code XXXX-XXXX-XXXX}), to search by the unique index: normalised as in the
     * institution's list ({@link CodeGenerator#normalize}); empty if it cannot be a code (different length or letters outside the alphabet).
     */
    static Optional<String> canonical(String typed) {
        if (typed == null || typed.length() > MAX_TYPED) return Optional.empty();
        String n = CodeGenerator.normalize(typed);
        if (n.length() != CODE_LENGTH || !n.chars().allMatch(c -> CodeGenerator.ALPHABET.indexOf(c) >= 0)) return Optional.empty();
        return Optional.of(n.substring(0, 4) + "-" + n.substring(4, 8) + "-" + n.substring(8));
    }

    /** Only the last 4 characters; a national ID of 4 or fewer shows none. Null or blank ⇒ null. */
    static String mask(String nationalId) {
        if (nationalId == null || nationalId.isBlank()) return null;
        String id = nationalId.strip();
        return id.length() <= 4 ? MASK : MASK + " " + id.substring(id.length() - 4);
    }

    private byte[] read(UUID assetId) {
        try (InputStream in = assets.open(assetId)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
