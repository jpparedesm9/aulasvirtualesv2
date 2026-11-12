package cloud.aulasvirtuales.lms.gamification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import cloud.aulasvirtuales.lms.forum.ActivityPostPublished;
import cloud.aulasvirtuales.lms.forum.AnswerAccepted;
import cloud.aulasvirtuales.lms.gamification.BadgeCode;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.notification.internal.NotificationRenderer;
import cloud.aulasvirtuales.lms.notification.internal.NotificationTypeRegistry;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Otorgamiento por eventos publicados directamente (sin pasar por el foro): idempotencia, concurrencia (bloqueo asesor por
 * usuario), entrega tras el commit del llamador, aislamiento por institución, tipo de aviso y textos. Spec §4, §5 y §7; Review
 * Focus 1, 2 y 3 del plan.
 */
class BadgeAwardingTest extends GamificationTestSupport {

    @Autowired ApplicationEventPublisher events;
    @Autowired BadgeAwarding awarding;
    @Autowired PlatformTransactionManager txManager;
    @Autowired NotificationTypeRegistry registry;
    @Autowired NotificationRenderer renderer;
    @Autowired UserAccounts accounts;

    private ActivityPostPublished post(UUID user, UUID space, boolean onTime) {
        return new ActivityPostPublished(user, course(), space, UUID.randomUUID(), onTime);
    }

    /** Publica el evento como lo haría el foro, sin transacción activa (el oyente concede de inmediato en una nueva). */
    private void publish(UUID tenant, Object event) {
        TenantContext.runAs(tenant, () -> events.publishEvent(event));
    }

    private void publish(Object event) { publish(t.tenantId(), event); }

    // ---------------------------------------------------------------- idempotencia

    @Test
    void twoIdenticalEventsGiveOneBadgeAndOneNotice() {
        ActivityPostPublished posted = post(studentId, UUID.randomUUID(), true);
        publish(posted);
        publish(posted);
        AnswerAccepted accepted = new AnswerAccepted(studentId, student2Id, course(), UUID.randomUUID(), UUID.randomUUID());
        publish(accepted);
        publish(accepted);

        assertThat(badges(studentId)).containsExactly("ACCEPTED_ANSWER", "FIRST_PARTICIPATION");
        assertThat(marks(studentId)).hasSize(1);
        assertThat(badgeNotices(studentId)).hasSize(2);
    }

    @Test
    void selfAcceptanceEventAwardsNothing() {
        publish(new AnswerAccepted(studentId, studentId, course(), UUID.randomUUID(), UUID.randomUUID()));
        assertThat(badges(studentId)).isEmpty();
        assertThat(badgeNotices(studentId)).isEmpty();
    }

    @Test
    void fourOnTimeMarksAreNotEnoughFifthAwardsOnTime5() {
        for (int i = 0; i < 4; i++) publish(post(studentId, UUID.randomUUID(), true));
        publish(post(studentId, UUID.randomUUID(), false));   // tarde: participa pero no suma
        assertThat(badges(studentId)).containsExactly("FIRST_PARTICIPATION");

        publish(post(studentId, UUID.randomUUID(), true));

        assertThat(badges(studentId)).containsExactly("FIRST_PARTICIPATION", "ON_TIME_5");
        assertThat(badgeNotices(studentId)).hasSize(2);
    }

    @Test
    void laterOnTimePostInTheSameActivityDoesNotFlipTheMark() {
        UUID space = UUID.randomUUID();
        publish(post(studentId, space, false));
        publish(post(studentId, space, true));
        assertThat(marks(studentId)).containsExactly(space + ":false");
    }

    // ---------------------------------------------------------------- concurrencia

    /**
     * Con 3 marcas a tiempo, dos transacciones del mismo estudiante registran a la vez la 4.ª y la 5.ª. Sin el bloqueo asesor
     * cada una contaría 4 (no ve la marca sin confirmar de la otra) y nadie concedería {@code ON_TIME_5}; con él, la segunda
     * espera al commit de la primera y cuenta 5.
     */
    @Test
    void simultaneousFourthAndFifthMarkStillAwardsOnTime5() throws Exception {
        for (int i = 0; i < 3; i++) publish(post(studentId, UUID.randomUUID(), true));
        TransactionTemplate tx = new TransactionTemplate(txManager);
        CountDownLatch fourthInserted = new CountDownLatch(1);
        CountDownLatch releaseFourth = new CountDownLatch(1);

        CompletableFuture<Void> fourth = CompletableFuture.runAsync(() -> TenantContext.runAs(t.tenantId(), () ->
                tx.executeWithoutResult(st -> {
                    awarding.onPost(post(studentId, UUID.randomUUID(), true));
                    fourthInserted.countDown();
                    await(releaseFourth);
                })));
        assertThat(fourthInserted.await(30, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Void> fifth = CompletableFuture.runAsync(() -> TenantContext.runAs(t.tenantId(), () ->
                tx.executeWithoutResult(st -> awarding.onPost(post(studentId, UUID.randomUUID(), true)))));

        waitUntilBlockedOnAdvisoryLockOrDone(fifth);
        releaseFourth.countDown();
        fourth.get(30, TimeUnit.SECONDS);
        fifth.get(30, TimeUnit.SECONDS);

        assertThat(marks(studentId)).hasSize(5);
        assertThat(badges(studentId)).containsExactly("FIRST_PARTICIPATION", "ON_TIME_5");
        assertThat(badgeNotices(studentId)).hasSize(2);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("latch");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Espera (como mucho 10 s) a que alguna sesión espere un bloqueo asesor, o a que la tarea termine (sin bloqueo no esperaría). */
    private void waitUntilBlockedOnAdvisoryLockOrDone(CompletableFuture<Void> task) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline && !task.isDone()) {
            if (!superuserList("SELECT pid::text FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND wait_event = 'advisory'").isEmpty()) {
                return;
            }
            Thread.sleep(20);
        }
    }

    // ---------------------------------------------------------------- entrega tras el commit

    @Test
    void awardsOnlyAfterTheCallerCommitsAndNeverOnRollback() {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        List<String> seenInside = new ArrayList<>();
        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(st -> {
            events.publishEvent(post(studentId, UUID.randomUUID(), true));
            seenInside.addAll(badges(studentId));   // otra conexión: aún nada
        }));
        assertThat(seenInside).isEmpty();
        assertThat(badges(studentId)).containsExactly("FIRST_PARTICIPATION");

        TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(st -> {
            events.publishEvent(new AnswerAccepted(studentId, student2Id, course(), UUID.randomUUID(), UUID.randomUUID()));
            st.setRollbackOnly();
        }));
        assertThat(badges(studentId)).containsExactly("FIRST_PARTICIPATION");
    }

    @Test
    void listenerNeverPropagatesAFailure() {
        failBadgeNotices();
        TransactionTemplate tx = new TransactionTemplate(txManager);

        assertThatCode(() -> publish(post(studentId, UUID.randomUUID(), true))).doesNotThrowAnyException();
        assertThatCode(() -> TenantContext.runAs(t.tenantId(), () -> tx.executeWithoutResult(st ->
                events.publishEvent(post(studentId, UUID.randomUUID(), true))))).doesNotThrowAnyException();

        assertThat(badges(studentId)).isEmpty();
        assertThat(marks(studentId)).isEmpty();
    }

    // ---------------------------------------------------------------- instituciones

    @Test
    void eventFromTenantANeverWritesInTenantB() {
        TestFixtures.ProvisionedTenant other = provision("gamif-b");

        publish(other.tenantId(), post(studentId, UUID.randomUUID(), true));   // usuario de A con el contexto de B
        publish(other.tenantId(), new AnswerAccepted(studentId, student2Id, course(), UUID.randomUUID(), UUID.randomUUID()));

        for (String table : List.of("badge_award", "activity_mark")) {
            assertThat(superuserList("SELECT count(*)::text FROM " + table + " WHERE tenant_id = ? OR user_id = ?", other.tenantId(), studentId))
                    .as(table).containsExactly("0");
        }

        publish(post(studentId, UUID.randomUUID(), true));   // en su institución sí
        assertThat(superuserList("SELECT tenant_id::text FROM badge_award WHERE user_id = ?", studentId)).containsExactly(t.tenantId().toString());
    }

    @Test
    void platformContextAwardsNothing() {
        publish(TenantContext.PLATFORM, post(studentId, UUID.randomUUID(), true));
        assertThat(superuserList("SELECT count(*)::text FROM badge_award WHERE user_id = ?", studentId)).containsExactly("0");
    }

    // ---------------------------------------------------------------- aviso y textos

    @Test
    void notificationTypeRegisteredInAppNotMandatory() {
        assertThat(registry.find(BADGE_EARNED)).contains(new NotificationType(BADGE_EARNED, NotificationMode.IN_APP, false));
    }

    @Test
    void mutedTypeAwardsWithoutNotice() {
        var r = api.put(student, "/api/tenant/notifications/preferences/types/" + BADGE_EARNED, "{\"mode\":\"NONE\"}");
        assertThat(r.getResponse().getStatus()).isBetween(200, 204);

        publish(post(studentId, UUID.randomUUID(), true));

        assertThat(badges(studentId)).containsExactly("FIRST_PARTICIPATION");
        assertThat(badgeNotices(studentId)).isEmpty();
    }

    @Test
    void badgeNameFollowsTheRecipientLocale() {
        TenantContext.runAs(t.tenantId(), () -> {
            UserAccount u = accounts.findById(studentId).orElseThrow();
            accounts.update(u.id(), u.displayName(), "en", u.timezone(), u.status(), null);
        });

        publish(new AnswerAccepted(studentId, student2Id, course(), UUID.randomUUID(), UUID.randomUUID()));

        assertThat(badgeNotices(studentId)).containsExactly("[\"ACCEPTED_ANSWER\", \"Accepted answer\"]");
        var en = renderer.render(BADGE_EARNED, List.of("ACCEPTED_ANSWER", "Accepted answer"), Locale.forLanguageTag("en"));
        assertThat(en.title()).contains("Accepted answer");
        var es = renderer.render(BADGE_EARNED, List.of("ACCEPTED_ANSWER", "Respuesta aceptada"), Locale.forLanguageTag("es"));
        assertThat(es.title()).contains("Respuesta aceptada");
        assertThat(es.body()).contains("Respuesta aceptada");
    }

    /** {@code NotificationMessagesCompletenessTest} cubre los seis textos del tipo; aquí, el nombre de cada insignia en es y en. */
    @Test
    void textsCompleteInSpanishAndEnglish() throws IOException {
        for (String file : List.of("messages.properties", "messages_en.properties")) {
            Properties texts = load(file);
            for (BadgeCode code : BadgeCode.values()) {
                assertThat(texts.getProperty("gamification.badge." + code.name() + ".name", "")).as("%s en %s", code, file).isNotBlank();
            }
            for (String key : List.of("title", "body", "email.subject", "email.body", "pref.label", "pref.description")) {
                assertThat(texts.getProperty("notification." + BADGE_EARNED + "." + key, "")).as("%s en %s", key, file).isNotBlank();
            }
        }
    }

    private static Properties load(String file) throws IOException {
        try (Reader in = new InputStreamReader(new ClassPathResource(file).getInputStream(), StandardCharsets.UTF_8)) {
            Properties texts = new Properties();
            texts.load(in);
            return texts;
        }
    }
}
