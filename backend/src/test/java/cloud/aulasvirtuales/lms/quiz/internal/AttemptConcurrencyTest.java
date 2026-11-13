package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.QuizFlowSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Intentos a la vez (Review Focus 1 y 4): 45 personas empiezan en el mismo instante un cuestionario con N casillas al azar de una
 * categoría de exactamente N preguntas, y dos pestañas guardan la misma pregunta con la misma secuencia.
 */
class AttemptConcurrencyTest extends QuizFlowSupport {

    private static final int STUDENTS = 45;
    private static final int N = 5;

    /** Cuestionario publicado con N casillas al azar de una categoría con N preguntas; devuelve el id del ítem. */
    private String randomQuiz() {
        String unit = newCategory(courseId, "Unidad");
        for (int i = 0; i < N; i++) newQuestion(courseId, "TRUE_FALSE", "P" + i, unit);
        String quizId = newQuiz(courseId, "Masivo");
        String slot = "{\"randomCategoryId\":\"" + unit + "\"}";
        structure(quizId, "[" + String.join(",", java.util.Collections.nCopies(N, slot)) + "]");
        publish(quizId);
        return quizId;
    }

    private <T> List<T> all(List<Future<T>> futures) throws Exception {
        List<T> out = new ArrayList<>();
        for (Future<T> f : futures) out.add(f.get(2, TimeUnit.MINUTES));
        return out;
    }

    @Test
    void fortyFiveStudentsStartAtOnceAndEachGetsTheWholeCategory() throws Exception {
        String quizId = randomQuiz();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < STUDENTS; i++) ids.add(api.createUser(admin, "masivo" + i));
        var enrol = api.post(admin, "/api/tenant/courses/" + courseId + "/enrollments", "{\"userIds\":[%s],\"roleCode\":\"student\"}"
                .formatted(ids.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(","))));
        assertThat(enrol).hasStatus(201);
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < STUDENTS; i++) tokens.add(api.login("masivo" + i, "ClaveUser123"));

        ExecutorService pool = Executors.newFixedThreadPool(STUDENTS);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<MvcTestResult>> futures = new ArrayList<>();
            for (String token : tokens) {
                futures.add(pool.submit(() -> {
                    go.await();
                    return api.post(token, quiz(quizId) + "/attempts", "{}");
                }));
            }
            go.countDown();
            List<MvcTestResult> results = all(futures);
            for (MvcTestResult r : results) assertThat(r).as(TenantApi.body(r)).hasStatus(201);
        } finally {
            pool.shutdownNow();
        }

        List<Map<String, Object>> perAttempt = new ArrayList<>();
        tenantSql(j -> perAttempt.addAll(j.queryForList("""
                SELECT a.id, count(*) AS slots, count(DISTINCT aq.question_id) AS distinct_questions
                  FROM quiz_attempt a JOIN quiz_attempt_question aq ON aq.attempt_id = a.id
                 WHERE a.item_id = ?::uuid GROUP BY a.id""", quizId)));
        assertThat(perAttempt).hasSize(STUDENTS);
        for (Map<String, Object> row : perAttempt) {
            assertThat(((Number) row.get("slots")).intValue()).isEqualTo(N);
            assertThat(((Number) row.get("distinct_questions")).intValue()).isEqualTo(N);
        }
    }

    @Test
    void twoWritesWithTheSameSeqOneWinsTheOtherGets409() throws Exception {
        String quizId = randomQuiz();
        var started = api.post(student, quiz(quizId) + "/attempts", "{}");
        assertThat(started).hasStatus(201);
        String attempt = quiz(quizId) + "/attempts/" + TenantApi.<String>json(started, "$.attemptId");

        for (int round = 1; round <= 5; round++) {
            int seq = round;
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch go = new CountDownLatch(1);
            try {
                Future<MvcTestResult> yes = pool.submit(() -> {
                    go.await();
                    return api.put(student, attempt + "/answers/0", "{\"response\":{\"type\":\"bool\",\"value\":true},\"seq\":" + seq + "}");
                });
                Future<MvcTestResult> no = pool.submit(() -> {
                    go.await();
                    return api.put(student, attempt + "/answers/0", "{\"response\":{\"type\":\"bool\",\"value\":false},\"seq\":" + seq + "}");
                });
                go.countDown();
                MvcTestResult a = yes.get(1, TimeUnit.MINUTES);
                MvcTestResult b = no.get(1, TimeUnit.MINUTES);
                List<Integer> statuses = List.of(a.getResponse().getStatus(), b.getResponse().getStatus());
                assertThat(statuses).containsExactlyInAnyOrder(204, 409);

                MvcTestResult loser = a.getResponse().getStatus() == 409 ? a : b;
                boolean winnerValue = loser == b;      // si perdió «false», ganó «true»
                assertThat(TenantApi.<String>json(loser, "$.code")).isEqualTo("QUIZ_STALE_ANSWER");
                assertThat(TenantApi.<Integer>json(loser, "$.seq")).isEqualTo(seq);
                assertThat(TenantApi.<Boolean>json(loser, "$.response.value")).isEqualTo(winnerValue);
                UUID attemptId = UUID.fromString(attempt.substring(attempt.lastIndexOf('/') + 1));
                assertThat(tenantQuery(Boolean.class,
                        "SELECT (response ->> 'value')::boolean FROM quiz_attempt_question WHERE attempt_id = ? AND position = 0", attemptId))
                        .isEqualTo(winnerValue);
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
