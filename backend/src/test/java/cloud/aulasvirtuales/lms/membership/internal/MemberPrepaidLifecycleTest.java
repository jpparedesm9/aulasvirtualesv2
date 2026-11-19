package cloud.aulasvirtuales.lms.membership.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.CancelReason;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Ciclo de vida de las membresías prepago de PagoPlux (spec 2026-11-18 §4.6 MEMBERSHIP, Task 10b): el repaso las vence al fin de lo pagado
 * sin gracia ni baja previa y sin llamar nunca a PayPal; «cancelar» las marca sin cortar el acceso ya pagado; no entran en el MRR; una
 * PENDING se abandona a las 48 h (no a las 24); y un pago sobre una cancelada con periodo por delante la renueva, respetando
 * {@code member_sub_one_renewing}. Los barridos recorren toda la base compartida: las aserciones filtran por la institución de la prueba.
 */
class MemberPrepaidLifecycleTest extends MembershipTestSupport {

    private static final int PRICE = 1500;

    @Autowired MembershipNotifier notifier;

    @BeforeEach
    void openPaidOffer() {
        PagoPluxTestSettings.configure(settings, rootId);
        community();
        offers.upsert(t.tenantId(), true, PRICE, "Club de lectura", null);
    }

    @AfterEach
    void disablePagoPlux() { PagoPluxTestSettings.clear(settings, rootId); }

    // ------------------------------------------------------------------ utilidades

    private static String tx() { return "TX-L-" + UUID.randomUUID(); }

    private UUID newUser(String username) { return UUID.fromString(api.createUser(admin, username)); }

    private MemberSub sub(UUID id) { return memberSubs.byId(id).orElseThrow(); }

    private long count(String sql) { return superuserCount(sql); }

    private static Instant plusMonth(Instant i) { return i.atOffset(ZoneOffset.UTC).plus(Period.ofMonths(1)).toInstant(); }

    /** Cobro prepago de la fila por el punto de entrada del servicio (como lo llama la liquidación). */
    private UUID pay(UUID subId) { return lifecycle.activatePrepaid(t.tenantId(), subId, tx(), PRICE, Instant.now()); }

    /** Miembro PagoPlux ACTIVE por un primer cobro: PENDING → ACTIVE [ahora, +1 mes) con sus matrículas. */
    private MemberSub paidMember(UUID userId) {
        UUID pending = memberRow(userId, SubscriptionStatus.PENDING, MemberSource.PAGOPLUX, PRICE);
        pay(pending);
        return sub(pending);
    }

    /** Mueve el fin del periodo ({@code expr}: expresión SQL, p. ej. {@code now() + interval '6 days'}). */
    private void setEnd(UUID subId, String expr) {
        superuser("UPDATE member_subscription SET current_period_end = " + expr + " WHERE id = '" + subId + "'");
    }

    private long membershipEnrollments(UUID userId, String status) {
        return count("""
                SELECT count(*) FROM enrollment e JOIN enrol_method m ON m.id = e.method_id
                 WHERE m.type = 'MEMBERSHIP' AND e.user_id = '%s' AND e.status = '%s'""".formatted(userId, status));
    }

    /** Peticiones que ha recibido FakePayPal desde que empezó la prueba (se reinicia en cada una). */
    private static long paypalRequests() {
        FakePayPal paypal = FakePayPal.get();
        return Stream.of("GET", "POST", "PATCH", "PUT", "DELETE").mapToLong(method -> paypal.count(method, "")).sum();
    }

    private UUID pendingAccount(String username) {
        return TenantContext.runAs(t.tenantId(), () -> userAccounts.createPending(new NewUser(username, username + "@x.test", "Socio " + username, "ClaveSocio123", "es"))).id();
    }

    private boolean accountExists(UUID userId) { return TenantContext.runAs(t.tenantId(), () -> userAccounts.findById(userId)).isPresent(); }

    private UserAccount.UserStatusView accountStatus(UUID userId) {
        return TenantContext.runAs(t.tenantId(), () -> userAccounts.findById(userId).orElseThrow().status());
    }

    /** PENDING de una fuente creada hace {@code hours} horas, con su cuenta PENDING; {@code createdAccount}: la creó el alta (la única que se borra). */
    private MemberSub pendingSince(UUID userId, MemberSource source, int hours, boolean createdAccount) {
        Instant created = Instant.now().minus(hours, ChronoUnit.HOURS);
        MemberSub s = new MemberSub(UUID.randomUUID(), t.tenantId(), userId, PRICE, SubscriptionStatus.PENDING, source, null, null, null, null, false, null,
                created, created);
        memberSubs.insert(s, createdAccount);
        return s;
    }

    // ------------------------------------------------------------------ vencimiento

    @Test
    void prepaidRowExpiresAtPeriodEndAndNotifies() {
        course("PPL-A", true);
        UUID userId = newUser("ppl1");
        MemberSub s = paidMember(userId);
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);

        lifecycle.sweep();   // con un mes por delante, el repaso la deja como está
        assertThat(sub(s.id()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(notices(MembershipNotificationTypes.EXPIRED)).isZero();

        setEnd(s.id(), "now() - interval '1 minute'");
        assertThat(lifecycle.isActiveMember(t.tenantId(), userId)).isFalse();   // tope duro aunque el repaso no haya pasado

        lifecycle.sweep();

        MemberSub after = sub(s.id());
        assertThat(after.status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(after.cancelAtPeriodEnd()).isFalse();   // vence sin que nadie pidiera la baja
        assertThat(notices(MembershipNotificationTypes.EXPIRED)).isEqualTo(1);
        assertThat(notices(MembershipNotificationTypes.MEMBER_LEFT)).isEqualTo(1);
        // MembershipChanged: la matrícula por membresía se suspende y se conserva
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isEqualTo(1);
        assertThat(membershipEnrollments(userId, "ACTIVE")).isZero();
        assertThat(paypalRequests()).isZero();

        lifecycle.sweep();   // otra pasada: nada nuevo
        assertThat(notices(MembershipNotificationTypes.EXPIRED)).isEqualTo(1);
    }

    @Test
    void expiringWarningIsSentOnce() {
        UUID userId = newUser("ppl2");
        MemberSub s = paidMember(userId);

        setEnd(s.id(), "now() + interval '8 days'");
        lifecycle.sweep();   // aún faltan más de 7 días
        assertThat(notices(MembershipNotificationTypes.PREPAID_EXPIRING)).isZero();

        setEnd(s.id(), "now() + interval '6 days'");
        lifecycle.sweep();
        assertThat(notices(MembershipNotificationTypes.PREPAID_EXPIRING)).isEqualTo(1);
        assertThat(sub(s.id()).expiringNotifiedAt()).isNotNull();
        lifecycle.sweep();   // una sola vez
        assertThat(notices(MembershipNotificationTypes.PREPAID_EXPIRING)).isEqualTo(1);

        pay(s.id());   // renueva: reinicia el aviso y alarga el periodo un mes
        assertThat(sub(s.id()).expiringNotifiedAt()).isNull();
        lifecycle.sweep();
        assertThat(notices(MembershipNotificationTypes.PREPAID_EXPIRING)).isEqualTo(1);   // el periodo nuevo está lejos

        setEnd(s.id(), "now() + interval '6 days'");
        lifecycle.sweep();   // a punto de vencer otra vez: se vuelve a avisar
        assertThat(notices(MembershipNotificationTypes.PREPAID_EXPIRING)).isEqualTo(2);
        assertThat(notices(MembershipNotificationTypes.EXPIRING)).isZero();   // nunca el texto de «cancelada» a quien no canceló
        assertThat(paypalRequests()).isZero();
    }

    // ------------------------------------------------------------------ cancelación

    @Test
    void cancelKeepsPaidAccessUntilEnd() {
        course("PPL-B", true);
        UUID userId = newUser("ppl3");
        MemberSub s = paidMember(userId);

        MemberSub returned = lifecycle.cancelByMember(t.tenantId(), userId, new CancelReason("PRICE", "Muy caro"));

        assertThat(returned.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        MemberSub marked = sub(s.id());
        assertThat(marked.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(marked.cancelAtPeriodEnd()).isTrue();
        assertThat(marked.currentPeriodEnd()).isEqualTo(s.currentPeriodEnd());   // lo pagado no se mueve
        assertThat(marked.cancellation().origin()).isEqualTo(CancelOrigin.SELF);
        assertThat(marked.cancellation().reasonCode()).isEqualTo("PRICE");
        assertThat(marked.cancellation().reasonText()).isEqualTo("Muy caro");
        assertThat(marked.cancellation().actor()).isEqualTo(userId);
        assertThat(marked.cancellation().pending()).isFalse();   // no hay nada que cancelar fuera: consta al instante
        assertThat(marked.cancellation().confirmedAt()).isCloseTo(marked.cancellation().requestedAt(), within(1, ChronoUnit.SECONDS));
        assertThat(lifecycle.isActiveMember(t.tenantId(), userId)).isTrue();
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);
        assertThat(notices(MembershipNotificationTypes.CANCELLED)).isEqualTo(1);   // «cancelada, acceso hasta…»
        assertThat(notices(MembershipNotificationTypes.MEMBER_CANCELLED)).isEqualTo(1);
        assertThat(notices(MembershipNotificationTypes.EXPIRED)).isZero();
        assertThat(paypalRequests()).isZero();

        lifecycle.cancelByMember(t.tenantId(), userId, null);   // repetirla no hace nada
        assertThat(sub(s.id()).cancellation().requestedAt()).isEqualTo(marked.cancellation().requestedAt());
        assertThat(notices(MembershipNotificationTypes.CANCELLED)).isEqualTo(1);
        assertThat(notices(MembershipNotificationTypes.MEMBER_CANCELLED)).isEqualTo(1);

        // a punto de terminar: conserva el acceso y ya no recibe recordatorios de renovación (solo el aviso de «cancelada», una vez)
        setEnd(s.id(), "now() + interval '2 days'");
        lifecycle.sweep();
        lifecycle.sweep();
        assertThat(sub(s.id()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(lifecycle.isActiveMember(t.tenantId(), userId)).isTrue();
        assertThat(notices(MembershipNotificationTypes.PREPAID_EXPIRING)).isZero();
        assertThat(notices(MembershipNotificationTypes.EXPIRING)).isEqualTo(1);

        // al fin del periodo vence, una sola vez y sin repetir el aviso de la baja
        setEnd(s.id(), "now() - interval '1 minute'");
        assertThat(lifecycle.isActiveMember(t.tenantId(), userId)).isFalse();
        lifecycle.sweep();
        assertThat(sub(s.id()).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(notices(MembershipNotificationTypes.EXPIRED)).isEqualTo(1);
        assertThat(notices(MembershipNotificationTypes.CANCELLED)).isEqualTo(1);
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isEqualTo(1);
        assertThat(paypalRequests()).isZero();
    }

    @Test
    void cancelAfterPeriodEndExpiresImmediately() {
        course("PPL-C", true);
        UUID userId = newUser("ppl4");
        MemberSub s = paidMember(userId);
        setEnd(s.id(), "now() - interval '2 days'");   // el periodo ya terminó y el repaso aún no pasó

        MemberSub returned = lifecycle.cancelByMember(t.tenantId(), userId, new CancelReason("OTHER", null));

        assertThat(returned.status()).isEqualTo(SubscriptionStatus.EXPIRED);
        MemberSub after = sub(s.id());
        assertThat(after.status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(after.cancelAtPeriodEnd()).isTrue();
        assertThat(after.cancellation().pending()).isFalse();
        assertThat(notices(MembershipNotificationTypes.EXPIRED)).isEqualTo(1);
        assertThat(notices(MembershipNotificationTypes.CANCELLED)).isZero();   // no le queda acceso que conservar
        assertThat(notices(MembershipNotificationTypes.MEMBER_CANCELLED)).isEqualTo(1);
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isEqualTo(1);
        assertThat(memberSubs.openOf(t.tenantId(), userId)).isEmpty();
        assertThat(paypalRequests()).isZero();
    }

    // ------------------------------------------------------------------ renovar tras vencer

    @Test
    void expiredPrepaidAllowsNewPendingRow() {
        course("PPL-D", true);
        UUID userId = newUser("ppl5");
        MemberSub s = paidMember(userId);
        // control: mientras la ACTIVE sin marcar siga abierta, member_sub_one_renewing impide una segunda
        assertThatThrownBy(() -> memberSubs.insert(MemberSub.pending(t.tenantId(), userId, PRICE, MemberSource.PAGOPLUX)))
                .isInstanceOf(DataIntegrityViolationException.class);

        setEnd(s.id(), "now() - interval '1 minute'");
        lifecycle.sweep();
        assertThat(sub(s.id()).status()).isEqualTo(SubscriptionStatus.EXPIRED);

        MemberSub renewal = MemberSub.pending(t.tenantId(), userId, PRICE, MemberSource.PAGOPLUX);
        memberSubs.insert(renewal);   // ya no bloquea: la vencida salió del índice
        assertThat(memberSubs.openOf(t.tenantId(), userId)).map(MemberSub::id).contains(renewal.id());

        // y la fila nueva se cobra como un alta: el miembro vuelve y recupera sus matrículas
        pay(renewal.id());
        assertThat(sub(renewal.id()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(sub(s.id()).status()).isEqualTo(SubscriptionStatus.EXPIRED);   // la vencida no se reabre
        assertThat(lifecycle.isActiveMember(t.tenantId(), userId)).isTrue();
        assertThat(membershipEnrollments(userId, "ACTIVE")).isEqualTo(1);
        assertThat(membershipEnrollments(userId, "SUSPENDED")).isZero();
    }

    // ------------------------------------------------------------------ PayPal no interviene

    @Test
    void sweepNeverCallsPayPalForPagoPlux() {
        UUID dueUser = newUser("ppl6a");
        UUID flaggedUser = newUser("ppl6b");
        UUID soonUser = newUser("ppl6c");
        UUID directUser = newUser("ppl6d");
        MemberSub due = paidMember(dueUser);
        MemberSub flagged = paidMember(flaggedUser);
        MemberSub soon = paidMember(soonUser);
        MemberSub direct = paidMember(directUser);
        UUID abandoned = pendingSince(pendingAccount("ppl6e"), MemberSource.PAGOPLUX, 49, true).id();
        lifecycle.cancelByMember(t.tenantId(), flaggedUser, null);
        setEnd(due.id(), "now() - interval '1 minute'");
        setEnd(flagged.id(), "now() - interval '1 minute'");
        setEnd(soon.id(), "now() + interval '5 days'");
        setEnd(direct.id(), "now() - interval '1 minute'");

        lifecycle.sweep();
        lifecycle.expireIfDue(sub(direct.id()), Duration.ofDays(7));   // por la ruta pública del vencimiento, aun con gracia

        assertThat(sub(due.id()).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(sub(flagged.id()).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(sub(direct.id()).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(sub(abandoned).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(sub(soon.id()).expiringNotifiedAt()).isNotNull();
        assertThat(paypalRequests()).isZero();   // ni lecturas, ni bajas, ni nada
    }

    @Test
    void mrrIgnoresPagoPlux() {
        UUID paypalUser = newUser("ppl7a");
        paidMember(newUser("ppl7b"));
        memberRow(paypalUser, SubscriptionStatus.ACTIVE, MemberSource.PAYPAL, 900);

        assertThat(memberSubs.mrrCents(t.tenantId())).isEqualTo(900);   // solo la de PayPal, que se renueva sola

        var income = api.get(admin, "/api/tenant/membership/income");
        assertThat(TenantApi.<Integer>json(income, "$.mrrCents")).isEqualTo(900);
        assertThat(TenantApi.<Integer>json(income, "$.activeMembers")).isEqualTo(2);   // pero la prepago sí es miembro
    }

    // ------------------------------------------------------------------ PENDING abandonadas (Ruling 11)

    @Test
    void abandonedPagoPluxPendingUsesTheLongerThreshold() {
        assertThat(MemberSubscriptionService.PAGOPLUX_PENDING_MAX_AGE).isEqualTo(Duration.ofHours(48));
        assertThat(MemberSubscriptionService.pendingMaxAge(MemberSource.PAGOPLUX)).isEqualTo(Duration.ofHours(48));
        assertThat(MemberSubscriptionService.pendingMaxAge(MemberSource.PAYPAL)).isEqualTo(Duration.ofHours(24));

        UUID youngUser = pendingAccount("ppl8a");
        UUID oldUser = pendingAccount("ppl8b");
        UUID existingUser = pendingAccount("ppl8c");
        UUID paypalUser = pendingAccount("ppl8d");
        UUID paypalYoungUser = pendingAccount("ppl8e");
        MemberSub young = pendingSince(youngUser, MemberSource.PAGOPLUX, 30, true);   // pasó las 24 h de PayPal pero no las 48
        MemberSub old = pendingSince(oldUser, MemberSource.PAGOPLUX, 49, true);
        MemberSub existing = pendingSince(existingUser, MemberSource.PAGOPLUX, 49, false);   // la cuenta no la creó el alta
        MemberSub paypal = pendingSince(paypalUser, MemberSource.PAYPAL, 25, true);   // PayPal conserva sus 24 h
        MemberSub paypalYoung = pendingSince(paypalYoungUser, MemberSource.PAYPAL, 23, true);

        lifecycle.sweep();

        assertThat(sub(young.id()).status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(accountExists(youngUser)).isTrue();
        assertThat(accountStatus(youngUser)).isEqualTo(UserAccount.UserStatusView.PENDING);

        assertThat(sub(old.id()).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(accountExists(oldUser)).isFalse();   // la creó el alta: se borra

        assertThat(sub(existing.id()).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(accountExists(existingUser)).isTrue();   // una cuenta que el alta no creó nunca se borra

        assertThat(sub(paypal.id()).status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(accountExists(paypalUser)).isFalse();
        assertThat(sub(paypalYoung.id()).status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(paypalRequests()).isZero();
    }

    // ------------------------------------------------------------------ pagar de nuevo una cancelada

    @Test
    void repaymentClearsTheCancellationFlag() {
        UUID userId = newUser("ppl9");
        MemberSub s = paidMember(userId);
        lifecycle.cancelByMember(t.tenantId(), userId, new CancelReason("PRICE", "Muy caro"));
        MemberSub cancelled = sub(s.id());
        assertThat(cancelled.cancelAtPeriodEnd()).isTrue();

        pay(s.id());   // «Renovar»: paga la misma fila antes de que termine

        MemberSub after = sub(s.id());
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.cancelAtPeriodEnd()).isFalse();   // el miembro renueva
        assertThat(after.cancellation()).isNull();
        assertThat(after.currentPeriodEnd()).isEqualTo(plusMonth(cancelled.currentPeriodEnd()));
        assertThat(after.expiringNotifiedAt()).isNull();
        assertThat(lifecycle.isActiveMember(t.tenantId(), userId)).isTrue();
        // el motivo se conserva para el análisis de bajas; solo se retira lo que decide que la baja sigue en pie
        assertThat(count("SELECT count(*) FROM member_subscription WHERE id = '" + s.id() + "' AND cancel_origin = 'SELF' AND cancel_reason_code = 'PRICE'"
                + " AND cancel_reason_text = 'Muy caro' AND cancel_actor = '" + userId + "' AND cancel_requested_at IS NULL AND cancel_confirmed_at IS NULL"
                + " AND NOT cancel_at_period_end")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM billing_payment WHERE member_subscription_id = '" + s.id() + "' AND provider = 'PAGOPLUX'")).isEqualTo(2);

        // vuelve a ser una fila que renueva: el repaso le avisa de nuevo y puede cancelarla otra vez con otro motivo
        setEnd(s.id(), "now() + interval '6 days'");
        lifecycle.sweep();
        assertThat(sub(s.id()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(notices(MembershipNotificationTypes.PREPAID_EXPIRING)).isEqualTo(1);   // vuelve a ser un miembro que renueva: recordatorio de renovación
        assertThat(notices(MembershipNotificationTypes.EXPIRING)).isZero();
        lifecycle.cancelByMember(t.tenantId(), userId, new CancelReason("OTHER", null));
        MemberSub again = sub(s.id());
        assertThat(again.cancelAtPeriodEnd()).isTrue();
        assertThat(again.cancellation().reasonCode()).isEqualTo("OTHER");
        assertThat(again.cancellation().reasonText()).isNull();
    }

    @Test
    void repaymentKeepsTheFlagIfTheUniqueIndexWouldBeViolated() {
        UUID userId = newUser("ppl10");
        MemberSub s = paidMember(userId);
        lifecycle.cancelByMember(t.tenantId(), userId, new CancelReason("PRICE", "Muy caro"));
        // con la fila marcada, el índice admite otra abierta sin marcar (un «Renovar» a medias): limpiar la marca de la primera lo violaría
        MemberSub other = MemberSub.pending(t.tenantId(), userId, PRICE, MemberSource.PAGOPLUX);
        memberSubs.insert(other);
        MemberSub cancelled = sub(s.id());

        UUID paymentId = pay(s.id());   // no lanza: el dinero se asienta y el periodo se alarga

        assertThat(paymentId).isNotNull();
        MemberSub after = sub(s.id());
        assertThat(after.status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(after.currentPeriodEnd()).isEqualTo(plusMonth(cancelled.currentPeriodEnd()));
        assertThat(after.cancelAtPeriodEnd()).isTrue();   // la marca se queda: quitarla violaría member_sub_one_renewing
        assertThat(after.cancellation()).isNotNull();   // y con ella, la baja entera
        assertThat(after.cancellation().reasonCode()).isEqualTo("PRICE");
        assertThat(after.cancellation().requestedAt()).isEqualTo(cancelled.cancellation().requestedAt());
        assertThat(sub(other.id()).status()).isEqualTo(SubscriptionStatus.PENDING);
        assertThat(count("SELECT count(*) FROM ledger_entry WHERE payment_id = '" + paymentId + "'")).isEqualTo(3);
        assertThat(lifecycle.isActiveMember(t.tenantId(), userId)).isTrue();
    }

    // ------------------------------------------------------------------ reglas puras y PayPal sin cambios

    @Test
    void dueAndInForceRulesBySource() {
        Instant now = Instant.now();
        Duration grace = Duration.ofDays(7);
        Instant past = now.minus(1, ChronoUnit.HOURS);
        Instant future = now.plus(1, ChronoUnit.DAYS);
        // PAGOPLUX: vence al pasar el fin, sin gracia ni marca; con periodo por delante no
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, past, false), now, grace)).isTrue();
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, past, true), now, grace)).isTrue();
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.PAGOPLUX, SubscriptionStatus.PAST_DUE, past, false), now, grace)).isTrue();
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, future, false), now, grace)).isFalse();
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, future, true), now, grace)).isFalse();
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.PAGOPLUX, SubscriptionStatus.PENDING, past, false), now, grace)).isFalse();
        // las demás fuentes, como siempre: PayPal con gracia salvo baja; MANUAL y FREE solo marcadas
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.PAYPAL, SubscriptionStatus.ACTIVE, past, false), now, grace)).isFalse();
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.PAYPAL, SubscriptionStatus.ACTIVE, past, true), now, grace)).isTrue();
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.PAYPAL, SubscriptionStatus.ACTIVE, now.minus(8, ChronoUnit.DAYS), false), now, grace)).isTrue();
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.MANUAL, SubscriptionStatus.ACTIVE, past, false), now, grace)).isFalse();
        assertThat(MemberSubscriptionService.isDue(row(MemberSource.MANUAL, SubscriptionStatus.ACTIVE, past, true), now, grace)).isTrue();
        // vigencia: la prepago es tope duro al fin (marcada o no); PayPal sin baja conserva la gracia
        assertThat(MemberSubscriptionService.inForce(row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, future, true), now, grace)).isTrue();
        assertThat(MemberSubscriptionService.inForce(row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, past, false), now, grace)).isFalse();
        assertThat(MemberSubscriptionService.inForce(row(MemberSource.PAYPAL, SubscriptionStatus.ACTIVE, past, false), now, grace)).isTrue();
    }

    /** «Mantener mi suscripción» crea una sucesora de PayPal: no se ofrece sobre una prepago cancelada (se renueva pagándola de nuevo). */
    @Test
    void keepIsNotOfferedForACancelledPrepaidRow() {
        Instant now = Instant.now();
        MemberSub cancelledPrepaid = row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, now.plus(10, ChronoUnit.DAYS), true);
        MemberSub cancelledPayPal = row(MemberSource.PAYPAL, SubscriptionStatus.ACTIVE, now.plus(10, ChronoUnit.DAYS), true);
        assertThat(MemberSubscriptionService.keepable(List.of(cancelledPrepaid), now)).isEmpty();
        assertThat(MemberSubscriptionService.keepable(List.of(cancelledPayPal), now)).contains(cancelledPayPal);   // PayPal, como siempre
    }

    /**
     * El resultado de siempre salvo para la prepago cancelada: una prepago SIN baja pedida sigue contando como «se renueva» (con una
     * PayPal cancelada a su lado no hay nada que mantener: el índice member_sub_one_renewing bloquearía la sucesora y daría 409).
     */
    @Test
    void keepableStillSkipsOnlyCancelledPrepaid() {
        Instant now = Instant.now();
        Instant ahead = now.plus(10, ChronoUnit.DAYS);
        MemberSub payPalCancelled = row(MemberSource.PAYPAL, SubscriptionStatus.ACTIVE, ahead, true);
        MemberSub prepaidRenewing = row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, ahead, false);
        MemberSub prepaidCancelled = row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, ahead, true);
        assertThat(MemberSubscriptionService.keepable(List.of(payPalCancelled, prepaidRenewing), now)).isEmpty();   // la sin marcar «renueva»
        assertThat(MemberSubscriptionService.keepable(List.of(prepaidRenewing, payPalCancelled), now)).isEmpty();
        assertThat(MemberSubscriptionService.keepable(List.of(prepaidRenewing), now)).isEmpty();
        assertThat(MemberSubscriptionService.keepable(List.of(prepaidCancelled), now)).isEmpty();   // la cancelada no es candidata
        assertThat(MemberSubscriptionService.keepable(List.of(prepaidCancelled, payPalCancelled), now)).contains(payPalCancelled);
        assertThat(MemberSubscriptionService.keepable(List.of(payPalCancelled), now)).contains(payPalCancelled);
    }

    // ------------------------------------------------------------------ texto del aviso «termina el…»

    private static Properties bundle(String file) throws IOException {
        Properties p = new Properties();
        try (var in = new InputStreamReader(new ClassPathResource(file).getInputStream(), StandardCharsets.UTF_8)) {
            p.load(in);
        }
        return p;
    }

    private List<String> inbox(String token, String type, String field) {
        return TenantApi.json(api.get(token, "/api/tenant/notifications"), "$.items[?(@.type == '" + type + "')]." + field);
    }

    /**
     * Quien no canceló recibe una invitación a renovar, nunca el texto de «canceló la renovación» (que es el de {@code membership.expiring}):
     * el aviso del buzón y el correo dicen «renueva desde Mi membresía», enlazan a la página de la membresía y no afirman ninguna baja.
     */
    @Test
    void nonCancelledPrepaidRowGetsTheRenewalReminderCopy() throws Exception {
        UUID userId = newUser("ppl11");
        String token = api.login("ppl11", "ClaveUser123");
        MemberSub s = paidMember(userId);
        mails.clear();
        setEnd(s.id(), "now() + interval '6 days'");

        lifecycle.sweep();

        assertThat(notices(MembershipNotificationTypes.PREPAID_EXPIRING)).isEqualTo(1);
        assertThat(notices(MembershipNotificationTypes.EXPIRING)).isZero();
        assertThat(inbox(token, "membership.expiring", "title")).isEmpty();
        assertThat(inbox(token, "membership.prepaid-expiring", "title")).singleElement().asString().contains("termina el");
        assertThat(inbox(token, "membership.prepaid-expiring", "body")).singleElement().asString()
                .contains("renuévela").contains("Mi membresía").doesNotContain("Canceló").doesNotContain("cancel");
        assertThat(inbox(token, "membership.prepaid-expiring", "link")).containsExactly("/profile/membership");
        assertThat(mails.sent()).filteredOn(m -> m.subject().contains("termina el")).singleElement()
                .satisfies(m -> assertThat(m.body()).contains("renuévela").contains("Mi membresía").doesNotContain("no se renovará").doesNotContain("Canceló"));
        // los dos idiomas traen el texto nuevo y ninguno afirma una cancelación
        Properties es = bundle("messages.properties");
        Properties en = bundle("messages_en.properties");
        for (String key : new String[] {"title", "body", "email.subject", "email.body", "pref.label", "pref.description"}) {
            String full = "notification.membership.prepaid-expiring." + key;
            assertThat(es.getProperty(full, "")).as(full).isNotBlank().doesNotContainIgnoringCase("cancel");
            assertThat(en.getProperty(full, "")).as(full).isNotBlank().doesNotContainIgnoringCase("cancel");
        }
        assertThat(es.getProperty("notification.membership.prepaid-expiring.email.body")).contains("«Mi membresía»");
        assertThat(en.getProperty("notification.membership.prepaid-expiring.email.body")).contains("\"My membership\"");
    }

    /** Quien canceló y conserva el acceso sigue recibiendo el aviso de siempre («conserva el acceso hasta…»), no el recordatorio de renovar. */
    @Test
    void cancelledPrepaidRowKeepsTheCancelledCopy() {
        UUID userId = newUser("ppl12");
        String token = api.login("ppl12", "ClaveUser123");
        MemberSub s = paidMember(userId);
        lifecycle.cancelByMember(t.tenantId(), userId, null);
        mails.clear();
        setEnd(s.id(), "now() + interval '6 days'");

        lifecycle.sweep();
        lifecycle.sweep();   // una sola vez

        assertThat(notices(MembershipNotificationTypes.EXPIRING)).isEqualTo(1);
        assertThat(notices(MembershipNotificationTypes.PREPAID_EXPIRING)).isZero();
        assertThat(inbox(token, "membership.expiring", "body")).singleElement().asString().contains("Canceló la renovación").contains("conserva el acceso");
        assertThat(inbox(token, "membership.prepaid-expiring", "title")).isEmpty();
        assertThat(mails.sent()).filteredOn(m -> m.subject().contains("termina el")).singleElement()
                .satisfies(m -> assertThat(m.body()).contains("no se renovará").contains("conserva el acceso"));
    }

    /** PayPal no cambia: sus canceladas reciben {@code membership.expiring} con el texto de siempre y nunca el recordatorio prepago. */
    @Test
    void payPalExpiringNoticeIsUnchanged() {
        MemberSub s = activeMember("ppl13");
        String token = api.login("ppl13", "ClaveSocio123");
        lifecycle.cancelByMember(t.tenantId(), s.userId(), null);
        setEnd(s.id(), "now() + interval '2 days'");

        lifecycle.sweep();

        assertThat(notices(MembershipNotificationTypes.EXPIRING)).isEqualTo(1);
        assertThat(notices(MembershipNotificationTypes.PREPAID_EXPIRING)).isZero();
        assertThat(inbox(token, "membership.expiring", "body")).singleElement().asString().contains("Canceló la renovación").contains("conserva el acceso");
        // una de PayPal sin baja que llegara al notificador tampoco recibe el recordatorio prepago
        MemberSub unmarked = row(MemberSource.PAYPAL, SubscriptionStatus.ACTIVE, Instant.now().plus(2, ChronoUnit.DAYS), false);
        assertThat(notifierType(unmarked)).isEqualTo(MembershipNotificationTypes.EXPIRING);
        assertThat(notifierType(row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, Instant.now().plus(2, ChronoUnit.DAYS), false)))
                .isEqualTo(MembershipNotificationTypes.PREPAID_EXPIRING);
        assertThat(notifierType(row(MemberSource.PAGOPLUX, SubscriptionStatus.ACTIVE, Instant.now().plus(2, ChronoUnit.DAYS), true)))
                .isEqualTo(MembershipNotificationTypes.EXPIRING);
    }

    /** Tipo de aviso que {@code MembershipNotifier.expiring} publica para una fila con esa forma: a un usuario real de la institución, mirando su buzón. */
    private String notifierType(MemberSub shape) {
        UUID userId = newUser("ppln" + UUID.randomUUID().toString().substring(0, 8));
        MemberSub s = new MemberSub(shape.id(), t.tenantId(), userId, PRICE, shape.status(), shape.source(), null, null, shape.currentPeriodStart(), shape.currentPeriodEnd(),
                shape.cancelAtPeriodEnd(), null, shape.createdAt(), shape.updatedAt());
        notifier.expiring(s);
        return superuserCount("SELECT count(*) FROM notification WHERE user_id = '" + userId + "' AND type = 'membership.prepaid-expiring'") == 1
                ? MembershipNotificationTypes.PREPAID_EXPIRING
                : superuserCount("SELECT count(*) FROM notification WHERE user_id = '" + userId + "' AND type = 'membership.expiring'") == 1
                        ? MembershipNotificationTypes.EXPIRING : "none";
    }

    private MemberSub row(MemberSource source, SubscriptionStatus status, Instant end, boolean cancel) {
        Instant now = Instant.now();
        return new MemberSub(UUID.randomUUID(), t.tenantId(), UUID.randomUUID(), PRICE, status, source, null, null, now.minus(20, ChronoUnit.DAYS), end, cancel, null,
                now, now);
    }
}
