package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.pagoplux.EcuadorId;
import cloud.aulasvirtuales.lms.pagoplux.PayerData;
import cloud.aulasvirtuales.lms.pagoplux.PayerRules;
import cloud.aulasvirtuales.lms.settings.SecretBox;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Validator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Perfiles de facturación guardados (spec docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md §5.3): los
 * datos del pagador que el checkout rellena la próxima vez, cifrados juntos con {@link SecretBox} y el contexto
 * {@code billing-profile:<institución>:<id>} (un valor copiado a otra fila no se abre). Hasta {@link #MAX} por ámbito; el primero nace
 * predeterminado, marcar otro lo mueve y borrar el predeterminado lo pasa al más reciente.
 * <p>
 * Quién puede qué lo decide la capa web: este servicio solo garantiza que un perfil personal es de {@code userId} y que nada sale de
 * {@code tenantId} (404 igual que uno inexistente). El permiso {@code billing:manage} de los de la institución lo comprueba el
 * controlador, con {@link #scopeOf} antes de editar o borrar. Los datos se validan con las mismas reglas que el pago
 * (las restricciones de {@link PayerData} y {@link PayerRules}): un perfil guardado no puede fallar luego al pagar por su forma. Ningún error ni registro lleva los datos.
 */
@Service
public class BillingProfileService {

    private static final Logger log = LoggerFactory.getLogger(BillingProfileService.class);

    /** Tope de perfiles por ámbito. */
    public static final int MAX = 5;
    static final int LABEL_MAX = 40;
    private static final Set<String> ID_TYPES = Set.of("CEDULA", "RUC");
    /** El orden en que {@link PayerRules#validated} comprueba los campos: con varios rechazos se nombra el primero, siempre el mismo. */
    private static final List<String> FIELD_ORDER = List.of("identification", "name", "address", "phone", "email");

    /** {@code INSTITUTION}: de la institución, para sus planes y paquetes; {@code PERSONAL}: del usuario, para su membresía. */
    public enum Scope { INSTITUTION, PERSONAL }

    /** Los seis datos del pagador; {@code idType} es {@code CEDULA} o {@code RUC}. Es lo único que va cifrado. */
    public record ProfileData(String idType, String identification, String name, String address, String phone, String email) { }

    /**
     * {@code readable=false}: la fila existe pero ya no se descifra (otra clave maestra, valor alterado); {@code data} va nulo y quedan
     * {@code id}, etiqueta, si es el predeterminado y la fecha, para poder borrarla o reescribirla. Cuenta para el tope igual que las demás.
     */
    public record Profile(UUID id, String label, boolean isDefault, boolean readable, ProfileData data, Instant updatedAt) { }

    /** {@code canSave} es {@code false} sin clave maestra: la lista va vacía y el checkout no ofrece guardar. */
    public record Listing(List<Profile> profiles, boolean canSave, int max) { }

    private final BillingProfileStore store;
    private final SecretBox box;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final Validator validator;

    public BillingProfileService(BillingProfileStore store, SecretBox box, ObjectMapper json, PlatformTransactionManager txManager, Validator validator) {
        this.store = store;
        this.box = box;
        this.json = json;
        this.tx = new TransactionTemplate(txManager);
        this.validator = validator;
    }

    /**
     * Los perfiles del ámbito con sus datos en claro. Uno que no se descifra (otra clave, valor alterado) va como ilegible
     * ({@code readable=false}, sin datos): sigue contando para el tope y se puede borrar o reescribir. Un solo aviso por llamada, con los ids.
     */
    public Listing list(UUID tenantId, UUID userId, Scope scope) {
        if (!box.available()) return new Listing(List.of(), false, MAX);
        List<BillingProfileStore.Row> rows = inTenant(tenantId, () -> store.list(tenantId, owner(scope, userId)));
        List<Profile> profiles = new ArrayList<>(rows.size());
        List<UUID> unreadable = new ArrayList<>();
        String cause = null;
        for (BillingProfileStore.Row row : rows) {
            try {
                profiles.add(profile(row, json.readValue(box.open(context(tenantId, row.id()), row.dataEnc()), ProfileData.class)));
            } catch (RuntimeException e) {   // GCM: IllegalStateException; un JSON inesperado: excepción de Jackson. Nunca el texto ni el dato
                profiles.add(new Profile(row.id(), row.label(), row.isDefault(), false, null, row.updatedAt()));
                unreadable.add(row.id());
                if (cause == null) cause = e.getClass().getSimpleName();
            }
        }
        if (!unreadable.isEmpty()) log.warn("Billing profiles not readable (profiles={}, cause={})", unreadable, cause);
        return new Listing(List.copyOf(profiles), true, MAX);
    }

    /**
     * Guarda un perfil nuevo con el consentimiento de {@code userId} (422 {@code field=consent} sin él). 409 {@code BILLING_PROFILE_LIMIT}
     * si el ámbito ya tiene {@link #MAX}; 503 {@code BILLING_PROFILE_UNAVAILABLE} sin clave maestra.
     */
    public Profile create(UUID tenantId, UUID userId, Scope scope, String label, ProfileData data, boolean makeDefault, boolean consent) {
        if (!box.available()) throw new DomainException(ErrorCode.BILLING_PROFILE_UNAVAILABLE);
        if (!consent) throw invalid("consent", "consent");
        String cleanLabel = label(label);
        ProfileData clean = validated(data);
        UUID id = UUID.randomUUID();
        UUID owner = owner(scope, userId);
        byte[] sealed = seal(tenantId, id, clean);   // CPU, fuera de la transacción
        return inTenant(tenantId, () -> {
            store.lockScope(tenantId, owner);
            int count = store.count(tenantId, owner);
            if (count >= MAX) throw new DomainException(ErrorCode.BILLING_PROFILE_LIMIT, MAX).withProperty("max", MAX);
            boolean isDefault = makeDefault || count == 0;
            if (isDefault) store.clearDefault(tenantId, owner);
            store.insert(tenantId, id, owner, cleanLabel, sealed, isDefault, userId);
            return profile(store.find(tenantId, id).orElseThrow(), clean);
        });
    }

    /**
     * Cambia etiqueta y datos; el consentimiento original se conserva. {@code makeDefault} marca este como predeterminado (desmarcando el
     * anterior); {@code false} lo deja como estaba: el predeterminado solo cambia marcando otro o borrándolo. No lee los datos anteriores: uno
     * ilegible se reescribe con la clave vigente y vuelve a leerse.
     */
    public Profile update(UUID tenantId, UUID userId, UUID id, String label, ProfileData data, boolean makeDefault) {
        if (!box.available()) throw new DomainException(ErrorCode.BILLING_PROFILE_UNAVAILABLE);
        String cleanLabel = label(label);
        ProfileData clean = validated(data);
        byte[] sealed = seal(tenantId, id, clean);   // CPU, fuera de la transacción
        return inTenant(tenantId, () -> {
            BillingProfileStore.Row row = visible(tenantId, userId, id);
            store.lockScope(tenantId, row.owner());
            if (makeDefault) store.clearDefault(tenantId, row.owner());
            if (!store.update(tenantId, id, cleanLabel, sealed, makeDefault, userId)) throw new DomainException(ErrorCode.NOT_FOUND);
            return profile(store.find(tenantId, id).orElseThrow(), clean);
        });
    }

    /**
     * Lo borra de verdad; si era el predeterminado, lo hereda el de {@code updated_at} más reciente del ámbito. No descifra nada: también
     * borra uno ilegible.
     */
    public void delete(UUID tenantId, UUID userId, UUID id) {
        inTenant(tenantId, () -> {
            BillingProfileStore.Row seen = visible(tenantId, userId, id);
            store.lockScope(tenantId, seen.owner());
            BillingProfileStore.Row row = visible(tenantId, userId, id);   // bajo el bloqueo: el predeterminado leído es el vigente
            if (!store.delete(tenantId, id)) throw new DomainException(ErrorCode.NOT_FOUND);
            if (row.isDefault()) store.promoteNewest(tenantId, row.owner());
            return null;
        });
    }

    /**
     * El ámbito de un perfil que {@code userId} puede ver: de la institución, o personal suyo. 404 si no existe, es de otra institución o
     * es personal de otro usuario. La capa web lo usa para exigir {@code billing:manage} antes de editar o borrar uno de la institución.
     */
    public Scope scopeOf(UUID tenantId, UUID userId, UUID id) {
        return inTenant(tenantId, () -> visible(tenantId, userId, id).owner() == null ? Scope.INSTITUTION : Scope.PERSONAL);
    }

    private BillingProfileStore.Row visible(UUID tenantId, UUID userId, UUID id) {
        return store.find(tenantId, id).filter(r -> r.owner() == null || r.owner().equals(userId))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /** Una transacción con la institución en contexto: es la que lleva {@code app.tenant_id} a la conexión (RLS forzada). */
    private <T> T inTenant(UUID tenantId, Supplier<T> work) {
        return TenantContext.runAs(tenantId, () -> tx.execute(s -> work.get()));
    }

    private byte[] seal(UUID tenantId, UUID id, ProfileData data) { return box.seal(context(tenantId, id), json.writeValueAsString(data)); }

    private static String context(UUID tenantId, UUID id) { return "billing-profile:" + tenantId + ":" + id; }

    private static UUID owner(Scope scope, UUID userId) { return scope == Scope.PERSONAL ? userId : null; }

    private static Profile profile(BillingProfileStore.Row row, ProfileData data) {
        return new Profile(row.id(), row.label(), row.isDefault(), true, data, row.updatedAt());
    }

    /** Sin espacios en los extremos; en blanco es «sin etiqueta». 422 {@code field=label} pasada de {@link #LABEL_MAX} caracteres. */
    private static String label(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String label = raw.strip();
        if (label.codePointCount(0, label.length()) > LABEL_MAX) throw invalid("label", "label");
        return label;
    }

    /**
     * Las reglas del pago: las restricciones del cuerpo del pedido ({@link PayerData}, las mismas que {@code PayerBody}: obligatorio, topes y
     * forma del correo), {@link PayerRules#validated} (identificación normalizada y el resto saneado) y que la identificación sea del tipo
     * elegido. Se guarda lo validado, no lo recibido. Los errores nombran {@code payer.<campo>}, nunca el valor.
     */
    private ProfileData validated(ProfileData raw) {
        if (raw.idType() == null || !ID_TYPES.contains(raw.idType())) throw invalid("idType", "payer.idType");
        PayerData received = new PayerData(raw.identification(), raw.name(), raw.phone(), raw.address(), raw.email());
        validator.validate(received).stream().map(v -> v.getPropertyPath().toString())
                .min(Comparator.comparingInt(FIELD_ORDER::indexOf))
                .ifPresent(field -> { throw invalid(field, "payer." + field); });
        PayerData payer = PayerRules.validated(received);
        if (!EcuadorId.matches(raw.idType(), payer.identification())) throw invalid("identification", "payer.identification");
        return new ProfileData(raw.idType(), payer.identification(), payer.name(), payer.address(), payer.phone(), payer.email());
    }

    private static DomainException invalid(String arg, String field) {
        return new DomainException(ErrorCode.VALIDATION, arg).withProperty("field", field);
    }
}
