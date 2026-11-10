package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.notification.internal.NotificationEmailComposer.Composed;
import cloud.aulasvirtuales.lms.notification.internal.NotificationStore.NewRow;
import cloud.aulasvirtuales.lms.notification.internal.PreferenceStore.Pref;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Publica avisos dentro de la transacción del llamador (o en una propia si no la hay): las filas se revierten con él y los
 * correos inmediatos salen solo tras el commit, cada uno con su propia captura de errores.
 */
@Service
class NotificationService implements Notifications {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    /** Ids por consulta de usuarios y de preferencias: acota el tamaño del IN (hasta 5000 destinatarios es una sola). */
    private static final int LOOKUP_CHUNK = 5000;

    private final NotificationTypeRegistry registry;
    private final NotificationStore store;
    private final PreferenceStore preferences;
    private final NotificationEmailComposer composer;
    private final NotificationProperties props;
    private final UserAccounts accounts;
    private final TenantLookup tenants;
    private final EmailSender email;

    NotificationService(NotificationTypeRegistry registry, NotificationStore store, PreferenceStore preferences, NotificationEmailComposer composer,
                        NotificationProperties props, UserAccounts accounts, TenantLookup tenants, EmailSender email) {
        this.registry = registry;
        this.store = store;
        this.preferences = preferences;
        this.composer = composer;
        this.props = props;
        this.accounts = accounts;
        this.tenants = tenants;
        this.email = email;
    }

    /**
     * Quita al actor, los nulos, los duplicados y las cuentas no activas; inserta una fila por destinatario cuyo modo no sea
     * {@code NONE} y pide correo a los de modo {@code ALL} hasta el tope, en el orden recibido.
     *
     * @throws IllegalArgumentException si el tipo no está registrado
     */
    @Override
    @Transactional
    public void publish(NotificationRequest request) {
        NotificationType type = registry.require(request.type());
        List<UserAccount> recipients = recipients(type, request);
        if (recipients.isEmpty()) return;
        Map<UUID, NotificationMode> modes = resolveModes(type, recipients, request.courseId());

        List<NewRow> rows = new ArrayList<>(recipients.size());
        List<UserAccount> emailTo = new ArrayList<>();
        int wantEmail = 0;
        for (UserAccount user : recipients) {
            NotificationMode mode = modes.get(user.id());
            if (mode == NotificationMode.NONE) continue;
            boolean emailRequested = false;
            if (mode == NotificationMode.ALL) {
                wantEmail++;
                emailRequested = emailTo.size() < props.maxEmailPerPublish();
                if (emailRequested) emailTo.add(user);
            }
            rows.add(new NewRow(UUID.randomUUID(), user.id(), type.code(), request.courseId(), request.actorId(), request.params(), request.link(), emailRequested));
        }
        if (wantEmail > emailTo.size()) {
            log.warn("Aviso {}: {} destinatarios piden correo y el tope es {}; {} quedan solo en la campana",
                    type.code(), wantEmail, props.maxEmailPerPublish(), wantEmail - emailTo.size());
        }
        store.insertAll(rows);
        if (!emailTo.isEmpty()) sendAfterCommit(type, request, emailTo, tenants.require());
    }

    /**
     * Destinatarios en el orden de su primera aparición, sin el actor, nulos ni duplicados. Solo cuentas ACTIVE, y también SUSPENDED si
     * el tipo lo declara ({@link NotificationType#deliverToSuspended()}); nunca PENDING.
     */
    private List<UserAccount> recipients(NotificationType type, NotificationRequest request) {
        LinkedHashSet<UUID> ids = new LinkedHashSet<>();
        for (UUID id : request.recipients()) {
            if (id != null && !id.equals(request.actorId())) ids.add(id);
        }
        Map<UUID, UserAccount> active = new HashMap<>();
        for (List<UUID> chunk : chunks(ids)) {
            for (UserAccount user : accounts.findAllById(chunk)) {
                boolean reachable = user.status() == UserAccount.UserStatusView.ACTIVE
                        || (type.deliverToSuspended() && user.status() == UserAccount.UserStatusView.SUSPENDED);
                if (reachable) active.put(user.id(), user);
            }
        }
        return ids.stream().map(active::get).filter(Objects::nonNull).toList();
    }

    /** Modo de cada destinatario; los obligatorios no consultan preferencias. */
    private Map<UUID, NotificationMode> resolveModes(NotificationType type, List<UserAccount> recipients, UUID courseId) {
        Map<UUID, NotificationMode> byCourse = new HashMap<>();
        Map<UUID, NotificationMode> byType = new HashMap<>();
        if (!type.mandatory()) {
            for (List<UUID> chunk : chunks(recipients.stream().map(UserAccount::id).toList())) {
                for (Pref pref : preferences.find(chunk, type.code(), courseId)) {
                    (pref.courseId() != null ? byCourse : byType).put(pref.userId(), pref.mode());
                }
            }
        }
        Map<UUID, NotificationMode> modes = new HashMap<>();
        for (UserAccount user : recipients) {
            modes.put(user.id(), ModeResolver.resolve(type, byCourse.get(user.id()), byType.get(user.id())));
        }
        return modes;
    }

    private static List<List<UUID>> chunks(Iterable<UUID> ids) {
        List<List<UUID>> chunks = new ArrayList<>();
        List<UUID> current = new ArrayList<>();
        for (UUID id : ids) {
            current.add(id);
            if (current.size() == LOOKUP_CHUNK) {
                chunks.add(current);
                current = new ArrayList<>();
            }
        }
        if (!current.isEmpty()) chunks.add(current);
        return chunks;
    }

    /**
     * Compone y entrega cada correo tras el commit; un fallo no afecta a los demás ni al productor. El registro del fallo
     * lleva solo el usuario, el tipo y la clase de la excepción: ni la dirección, ni los parámetros, ni el mensaje.
     */
    private void sendAfterCommit(NotificationType type, NotificationRequest request, List<UserAccount> recipients, TenantInfo tenant) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (UserAccount user : recipients) {
                    try {
                        Composed composed = composer.compose(type, request.params(), request.link(), user, tenant);
                        email.sendBulk(tenant.id(), composed.to(user.email()));
                    } catch (RuntimeException e) {
                        log.warn("No se pudo enviar el correo del aviso {} al usuario {}: {}", type.code(), user.id(), e.getClass().getName());
                    }
                }
            }
        });
    }
}
