package cloud.aulasvirtuales.lms.gamification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * Flujo real: los endpoints del foro publican los eventos, el oyente concede tras el commit (en una transacción nueva) y avisa en
 * la campana. Spec §4, §5 y §7; Review Focus 1, 2, 4 y 5 del plan.
 */
@ExtendWith(OutputCaptureExtension.class)
class GamificationFlowTest extends GamificationTestSupport {

    private static final String FIRST = "FIRST_PARTICIPATION";
    private static final String ON_TIME = "ON_TIME_5";
    private static final String ACCEPTED = "ACCEPTED_ANSWER";

    // ---------------------------------------------------------------- FIRST_PARTICIPATION

    @Test
    void firstPostAwardsFirstParticipationOnceAndNotifiesOnce() {
        String sp = activity(inAMonth(), false);
        String topic = topicOk(student, sp, "Mi aporte");
        replyOk(student, sp, topic);
        topicOk(student, activity(inAMonth(), false), "Otra actividad");

        assertThat(badges(studentId)).containsExactly(FIRST);
        assertThat(badgeNotices(studentId)).singleElement().isEqualTo("[\"FIRST_PARTICIPATION\", \"Primera participación\"]");
        // en la campana, IN_APP: con el nombre de la insignia y el enlace al perfil
        var bell = api.get(student, "/api/tenant/notifications");
        assertThat(TenantApi.<List<Object>>json(bell, "$.items[?(@.type=='gamification.badge-earned')].title"))
                .singleElement().asString().contains("Primera participación");
        assertThat(TenantApi.<List<Object>>json(bell, "$.items[?(@.type=='gamification.badge-earned')].link"))
                .containsExactly("/profile#badges");
        assertThat(this.<Long>tenantSql(j -> j.queryForObject(
                "SELECT count(*) FROM notification WHERE user_id = ? AND type = ? AND email_requested_at IS NOT NULL", Long.class,
                studentId, BADGE_EARNED))).isZero();
        assertThat(badges(student2Id)).isEmpty();
    }

    @Test
    void wallPostAwardsNothing() {
        var r = api.post(student, forum() + "/topics",
                "{\"category\":\"GENERAL\",\"title\":\"En el muro\",\"body\":\"Cuerpo\",\"attachmentIds\":[]}");
        assertThat(r).hasStatus(201);
        assertThat(badges(studentId)).isEmpty();
        assertThat(marks(studentId)).isEmpty();
    }

    @Test
    void secondPostInSameActivityDoesNotAddAMark() {
        String sp = activity(inAMonth(), false);
        String topic = topicOk(student, sp, "Primero");
        replyOk(student, sp, topic);
        topicOk(student, sp, "Segundo");

        assertThat(marks(studentId)).containsExactly(sp + ":true");
    }

    @Test
    void fourOnTimeActivitiesAreNotEnoughFifthAwardsOnTime5() {
        for (int i = 0; i < 4; i++) topicOk(student, activity(inAMonth(), false), "A tiempo " + i);
        assertThat(badges(studentId)).containsExactly(FIRST);

        topicOk(student, activity(inAMonth(), false), "La quinta");

        assertThat(badges(studentId)).containsExactly(FIRST, ON_TIME);
        assertThat(badgeNotices(studentId)).hasSize(2).last().isEqualTo("[\"ON_TIME_5\", \"A tiempo\"]");
    }

    @Test
    void firstPostLateThenOnTimeDoesNotCount() {
        String sp = activity(inAMonth(), false);
        tenantSql(j -> j.update("UPDATE forum_activity SET due_at = now() - interval '1 day' WHERE space_id = ?::uuid", sp));
        topicOk(student, sp, "Tarde");
        tenantSql(j -> j.update("UPDATE forum_activity SET due_at = now() + interval '30 days' WHERE space_id = ?::uuid", sp));
        topicOk(student, sp, "Ahora a tiempo");

        assertThat(marks(studentId)).containsExactly(sp + ":false");
        // con otras cuatro a tiempo siguen siendo cuatro: la actividad tardía no completa ON_TIME_5
        for (int i = 0; i < 4; i++) topicOk(student, activity(inAMonth(), false), "A tiempo " + i);
        assertThat(badges(studentId)).containsExactly(FIRST);
    }

    @Test
    void activityWithoutDueDateParticipatesButNotOnTime() {
        String sp = activity("null", false);
        topicOk(student, sp, "Sin plazo");

        assertThat(badges(studentId)).containsExactly(FIRST);
        assertThat(marks(studentId)).containsExactly(sp + ":false");
    }

    // ---------------------------------------------------------------- ACCEPTED_ANSWER

    @Test
    void acceptedAnswerAwardsOnlyForAnotherAccepter() {
        String sp = activity("null", true);
        String topic = topicOk(student, sp, "Duda");
        String reply = replyOk(student2, sp, topic);

        assertThat(accept(student, sp, topic, reply)).hasStatusOk();

        assertThat(badges(student2Id)).containsExactly(ACCEPTED, FIRST);
        assertThat(badges(studentId)).containsExactly(FIRST);
        assertThat(badgeNotices(student2Id)).contains("[\"ACCEPTED_ANSWER\", \"Respuesta aceptada\"]");
    }

    @Test
    void selfAcceptanceAwardsNothing() {
        String sp = activity("null", true);
        String topic = topicOk(student, sp, "Duda");
        String own = replyOk(student, sp, topic);

        assertThat(accept(student, sp, topic, own)).hasStatusOk();

        assertThat(badges(studentId)).containsExactly(FIRST);
    }

    @Test
    void onlyTheFirstAcceptedAnswerNotifies() {
        String sp = activity("null", true);
        String t1 = topicOk(student, sp, "Duda 1");
        String t2 = topicOk(student, sp, "Duda 2");
        String r1 = replyOk(student2, sp, t1);
        String r2 = replyOk(student2, sp, t2);

        assertThat(accept(student, sp, t1, r1)).hasStatusOk();
        assertThat(accept(teacher, sp, t2, r2)).hasStatusOk();
        assertThat(api.delete(student, space(sp) + "/topics/" + t1 + "/accepted")).hasStatus(204);
        assertThat(accept(student, sp, t1, r1)).hasStatusOk();   // se vuelve a aceptar: el evento llega otra vez

        assertThat(badges(student2Id)).containsExactly(ACCEPTED, FIRST);
        assertThat(badgeNotices(student2Id)).filteredOn(p -> p.contains(ACCEPTED)).hasSize(1);
    }

    @Test
    void moderatorNeverEarns() {
        String sp = activity(inAMonth(), true);
        String topic = topicOk(student, sp, "Duda");
        String teacherReply = replyOk(teacher, sp, topic);
        topicOk(teacher, sp, "Tema docente");

        assertThat(accept(student, sp, topic, teacherReply)).hasStatusOk();   // la alumna acepta la respuesta de la docente

        assertThat(badges(teacherId)).isEmpty();
        assertThat(marks(teacherId)).isEmpty();
        assertThat(badgeNotices(teacherId)).isEmpty();
    }

    // ---------------------------------------------------------------- nada se revoca

    @Test
    void deletingPostOrActivityKeepsBadges() {
        String sp = activity(inAMonth(), true);
        String topic = topicOk(student2, sp, "Duda");
        String reply = replyOk(student, sp, topic);
        assertThat(accept(student2, sp, topic, reply)).hasStatusOk();
        assertThat(badges(studentId)).containsExactly(ACCEPTED, FIRST);

        assertThat(api.delete(student2, space(sp) + "/topics/" + topic + "/accepted")).hasStatus(204);
        assertThat(api.delete(student, space(sp) + "/posts/" + reply)).hasStatus(204);
        assertThat(api.delete(teacher, "/api/tenant/items/" + itemOf(sp))).hasStatus(204);
        assertThat(this.<Long>tenantSql(j -> j.queryForObject("SELECT count(*) FROM forum_space WHERE id = ?::uuid", Long.class, sp))).isZero();

        assertThat(badges(studentId)).containsExactly(ACCEPTED, FIRST);
        assertThat(marks(studentId)).containsExactly(sp + ":true");
    }

    // ---------------------------------------------------------------- fallos y aislamiento

    @Test
    void forumRequestStillSucceedsWhenAwardingFails() {
        String sp = activity(inAMonth(), false);
        failBadgeNotices();

        var r = topicIn(student, sp, "Mi aporte");

        assertThat(r).hasStatus(201);
        String topic = TenantApi.json(r, "$.topic.id");
        assertThat(api.get(student, space(sp) + "/topics/" + topic)).hasStatusOk();
        // el aviso falló dentro de la transacción del otorgamiento: se revierten también la insignia y la marca
        assertThat(badges(studentId)).isEmpty();
        assertThat(marks(studentId)).isEmpty();
        assertThat(badgeNotices(studentId)).isEmpty();

        dropFailingTrigger();   // la próxima participación la concede
        replyOk(student, sp, topic);
        assertThat(badges(studentId)).containsExactly(FIRST);
        assertThat(badgeNotices(studentId)).hasSize(1);
    }

    @Test
    void eventFromTenantANeverWritesInTenantB() {
        TestFixtures.ProvisionedTenant other = provision("gamif-b");

        String sp = activity(inAMonth(), false);
        topicOk(student, sp, "Desde A");
        drain();   // la concesión corre en la cola, tras el commit: la lectura con superusuario debe esperarla

        assertThat(superuserList("SELECT tenant_id::text FROM badge_award WHERE user_id = ?", studentId))
                .containsExactly(t.tenantId().toString());
        assertThat(superuserList("SELECT tenant_id::text FROM activity_mark WHERE user_id = ?", studentId))
                .containsExactly(t.tenantId().toString());
        assertThat(superuserList("SELECT count(*)::text FROM badge_award WHERE tenant_id = ?", other.tenantId())).containsExactly("0");
        assertThat(superuserList("SELECT count(*)::text FROM activity_mark WHERE tenant_id = ?", other.tenantId())).containsExactly("0");
        assertThat(superuserList("SELECT count(*)::text FROM notification WHERE tenant_id = ? AND type = ?", other.tenantId(), BADGE_EARNED))
                .containsExactly("0");
        // y desde B (RLS) no se ve nada de A
        assertThat(this.<Long>tenantSql(other.tenantId(), j -> j.queryForObject("SELECT count(*) FROM badge_award", Long.class))).isZero();
    }

    // ---------------------------------------------------------------- cola tras el commit (revisión I1)

    /** Ocupa los {@value BadgeDispatcher#WORKERS} trabajadores hasta que se suelte {@code release}. */
    private void blockWorkers(CountDownLatch release) throws InterruptedException {
        CountDownLatch started = new CountDownLatch(BadgeDispatcher.WORKERS);
        for (int i = 0; i < BadgeDispatcher.WORKERS; i++) {
            dispatcher.submit("prueba", UUID.randomUUID(), () -> {
                started.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
    }

    /**
     * La petición del foro vuelve sin haber empezado el otorgamiento: solo lo encola (la hebra de la petición nunca pide una
     * segunda conexión mientras retiene la del foro). Al soltar a los trabajadores se concede.
     */
    @Test
    void awardRunsOffTheRequestThread() throws Exception {
        String sp = activity(inAMonth(), false);
        CountDownLatch release = new CountDownLatch(1);
        try {
            blockWorkers(release);

            assertThat(topicIn(student, sp, "Mi aporte")).hasStatus(201);

            assertThat(dispatcher.pending()).isEqualTo(BadgeDispatcher.WORKERS + 1);   // los bloqueados y el otorgamiento, en cola
            assertThat(rawBadges(studentId)).isEmpty();
        } finally {
            release.countDown();
        }
        assertThat(badges(studentId)).containsExactly(FIRST);
        assertThat(badgeNotices(studentId)).hasSize(1);
    }

    /** Con la cola llena el otorgamiento se descarta con un aviso sin datos personales; el foro responde 201 igualmente. */
    @Test
    void queueOverflowDropsTheEventAndNeverFailsTheForumRequest(CapturedOutput output) throws Exception {
        String sp = activity(inAMonth(), false);
        CountDownLatch release = new CountDownLatch(1);
        String topic;
        try {
            blockWorkers(release);
            for (int i = 0; i < BadgeDispatcher.QUEUE_CAPACITY; i++) dispatcher.submit("relleno", UUID.randomUUID(), () -> { });

            var r = topicIn(student, sp, "Sin sitio en la cola");

            assertThat(r).hasStatus(201);
            topic = TenantApi.json(r, "$.topic.id");
        } finally {
            release.countDown();
        }
        String root = rootOf(sp, topic);
        assertThat(output.getOut()).contains("Insignia descartada (ActivityPostPublished del mensaje " + root + "): cola llena");
        String warn = output.getOut().lines().filter(l -> l.contains("Insignia descartada (ActivityPostPublished")).findFirst().orElseThrow();
        assertThat(warn).doesNotContain("alumna", "Usuario", studentId.toString(), t.slug());
        assertThat(badges(studentId)).isEmpty();   // descartado: no se recupera
        assertThat(api.get(student, space(sp) + "/topics/" + topic)).hasStatusOk();

        replyOk(student, sp, topic);   // la siguiente participación sí lo concede
        assertThat(badges(studentId)).containsExactly(FIRST);
        assertThat(dispatcher.awaitIdle(Duration.ofSeconds(5))).isTrue();
    }
}
