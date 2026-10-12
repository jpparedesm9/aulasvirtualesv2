package cloud.aulasvirtuales.lms.gamification.internal;

import cloud.aulasvirtuales.lms.forum.ActivityPostPublished;
import cloud.aulasvirtuales.lms.forum.AnswerAccepted;
import cloud.aulasvirtuales.lms.gamification.BadgeCode;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.notification.NotificationRequest;
import cloud.aulasvirtuales.lms.notification.Notifications;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reglas de otorgamiento (spec §5). Corre en la transacción del llamador ({@link BadgeEventListener} abre una nueva por evento):
 * la marca, la insignia y su aviso se confirman juntos o ninguno, así que un aviso que falla revierte también la insignia (spec
 * §7). Cada concesión es {@code INSERT … ON CONFLICT DO NOTHING} y solo una fila nueva publica el aviso: repetir un evento no
 * duplica ni la insignia ni el aviso. Nada se revoca.
 */
@Component
class BadgeAwarding {

    static final String BADGE_EARNED = "gamification.badge-earned";
    static final String LINK = "/profile#badges";
    /** Actividades con el primer mensaje a tiempo que pide {@link BadgeCode#ON_TIME_5} (spec §12: constante de código). */
    static final int ON_TIME_TARGET = 5;
    private static final Locale DEFAULT_LOCALE = Locale.forLanguageTag("es");

    private final BadgeStore store;
    private final Notifications notifications;
    private final UserAccounts accounts;
    private final Messages messages;

    BadgeAwarding(BadgeStore store, Notifications notifications, UserAccounts accounts, Messages messages) {
        this.store = store;
        this.notifications = notifications;
        this.accounts = accounts;
        this.messages = messages;
    }

    /**
     * Participación en una actividad: bloquea al usuario (serializa sus marcas concurrentes), registra la marca de la actividad si
     * es la primera, concede {@link BadgeCode#FIRST_PARTICIPATION} y, con {@value #ON_TIME_TARGET} o más marcas a tiempo,
     * {@link BadgeCode#ON_TIME_5}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void onPost(ActivityPostPublished e) {
        store.lockUser(e.userId());
        Optional<UserAccount> user = member(e.userId());
        if (user.isEmpty()) return;
        store.insertMark(e.userId(), e.spaceId(), e.onTime(), Instant.now());   // first_post_at = momento del otorgamiento
        award(user.get(), BadgeCode.FIRST_PARTICIPATION, e.courseId(), e.spaceId());
        if (store.countOnTimeMarks(e.userId()) >= ON_TIME_TARGET) {
            award(user.get(), BadgeCode.ON_TIME_5, e.courseId(), e.spaceId());
        }
    }

    /** Respuesta aceptada por otra persona: {@link BadgeCode#ACCEPTED_ANSWER}; aceptarse a sí mismo no cuenta. */
    @Transactional(propagation = Propagation.MANDATORY)
    void onAccepted(AnswerAccepted e) {
        if (e.authorId().equals(e.accepterId())) return;
        store.lockUser(e.authorId());
        member(e.authorId()).ifPresent(user -> award(user, BadgeCode.ACCEPTED_ANSWER, e.courseId(), e.spaceId()));
    }

    /**
     * La cuenta, solo si es de la institución del contexto (la lectura pasa por la RLS): un evento con un usuario ajeno (o borrado
     * entre el commit y el oyente) no escribe nada. Sin esto, la FK a {@code app_user} (que no aplica la RLS) dejaría crear en esta
     * institución una fila de un usuario de otra.
     */
    private Optional<UserAccount> member(UUID userId) {
        UUID tenant = TenantContext.require();
        return accounts.findById(userId).filter(u -> tenant.equals(u.tenantId()));
    }

    private void award(UserAccount user, BadgeCode code, UUID courseId, UUID spaceId) {
        if (!store.insertAward(user.id(), code, courseId, spaceId)) return;
        // el renderizado de los avisos solo sustituye parámetros posicionales: el nombre va ya traducido al idioma del destinatario
        // ({1}); el código ({0}) queda como dato estable
        String name = messages.get(localeOf(user), "gamification.badge." + code.name() + ".name");
        notifications.publish(new NotificationRequest(BADGE_EARNED, List.of(user.id()), null, courseId,
                List.of(code.name(), NotificationRequest.clampParam(name)), LINK));
    }

    private static Locale localeOf(UserAccount user) {
        return user.locale() == null || user.locale().isBlank() ? DEFAULT_LOCALE : Locale.forLanguageTag(user.locale());
    }
}
