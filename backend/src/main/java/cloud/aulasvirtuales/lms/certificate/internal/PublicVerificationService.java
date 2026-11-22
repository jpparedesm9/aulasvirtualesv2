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
 * Verificación pública de un certificado (spec frente C §7): sin sesión, en la institución del host (también suspendida, §10). Lo que
 * se muestra sale de la foto; la cédula, solo si la plantilla la imprimió y enmascarada; nunca el motivo de revocación. Un código que no
 * existe y uno de otra institución son lo mismo: vacío.
 */
@Service
public class PublicVerificationService {

    /** La institución que emitió, con su logo actual (nulo si no tiene). */
    public record Institution(String name, String logoUrl) { }

    /**
     * Lo que ve quien verifica. {@code status}: {@code VALID} o {@code REVOKED}; {@code nationalIdMasked}: {@code "•••••• 5678"} o nulo;
     * {@code hours}, {@code start} y {@code end}: nulos si la plantilla no los imprimió; {@code revokedAt}: nulo si está vigente.
     * {@code issuedOn} y {@code revokedOn}: esos instantes como día en la zona de la plataforma ({@code app.certificate.zone}), el impreso en el PDF.
     */
    public record Verification(String status, CertificateType type, String participantName, String nationalIdMasked, String courseName,
                               BigDecimal hours, LocalDate start, LocalDate end, Instant issuedAt, LocalDate issuedOn, Instant revokedAt, LocalDate revokedOn, String code,
                               Institution institution) { }

    static final String MASK = "••••••";
    /** Más de esto no puede ser un código (12 caracteres con separadores y espacios de sobra): ni se normaliza. */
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

    /** El certificado con ese código en la institución actual, como lo ve quien verifica; vacío si no existe en ella. */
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

    /** El PDF de un certificado vigente con ese código en la institución actual; vacío si no existe, está revocado o no tiene PDF. */
    @Transactional(readOnly = true)
    public Optional<Pdf> validPdf(String typed) {
        return find(typed).filter(c -> "VALID".equals(c.status()) && c.pdfAssetId() != null)
                .map(c -> new Pdf(c.code(), read(c.pdfAssetId())));
    }

    /** Los bytes del PDF y el código con el que se nombra el archivo. */
    public record Pdf(String code, byte[] content) { }

    private Optional<Verified> find(String typed) {
        Optional<UUID> tenant = TenantContext.current();
        if (tenant.isEmpty() || TenantContext.PLATFORM.equals(tenant.get())) return Optional.empty();
        return canonical(typed).flatMap(store::verified);
    }

    /**
     * Lo escrito llevado al formato guardado ({@code XXXX-XXXX-XXXX}), para buscar por el índice único: normalizado como en la lista de
     * la institución ({@link CodeGenerator#normalize}); vacío si no puede ser un código (largo distinto o letras fuera del alfabeto).
     */
    static Optional<String> canonical(String typed) {
        if (typed == null || typed.length() > MAX_TYPED) return Optional.empty();
        String n = CodeGenerator.normalize(typed);
        if (n.length() != CODE_LENGTH || !n.chars().allMatch(c -> CodeGenerator.ALPHABET.indexOf(c) >= 0)) return Optional.empty();
        return Optional.of(n.substring(0, 4) + "-" + n.substring(4, 8) + "-" + n.substring(8));
    }

    /** Solo los 4 últimos caracteres; una cédula de 4 o menos no deja ver ninguno. Nula o en blanco ⇒ nulo. */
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
