package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Con la gracia desactivada (0s) la reutilización de un refresh rotado revoca toda la familia (comportamiento estricto). */
@TestPropertySource(properties = "app.auth.refresh-reuse-grace=0s")
class RefreshGraceTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;

    TestFixtures.ProvisionedTenant a;

    @BeforeEach
    void seed() {
        a = fixtures.provision("grace-a");
    }

    private MvcTestResult login() {
        return mvc.post().uri("/api/auth/login").header("Host", a.host()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(a.adminEmail(), a.adminPassword())).exchange();
    }

    private MvcTestResult refresh(String token) {
        return mvc.post().uri("/api/auth/refresh").header("Host", a.host())
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + token + "\"}").exchange();
    }

    private static String refreshToken(MvcTestResult r) {
        try {
            return JsonPath.read(r.getResponse().getContentAsString(), "$.refreshToken").toString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void reuseWithoutGraceRevokesFamily() {
        String refresh1 = refreshToken(login());
        MvcTestResult r2 = refresh(refresh1);
        assertThat(r2).hasStatusOk();
        String refresh2 = refreshToken(r2);

        assertThat(refresh(refresh1)).hasStatus(401);
        assertThat(refresh(refresh2)).hasStatus(401);
    }

    @Test
    void concurrentRefreshWithoutGraceRevokesFamilyIncludingWinner() throws Exception {
        String refresh1 = refreshToken(login());
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcTestResult>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futures.add(pool.submit(() -> { start.await(); return refresh(refresh1); }));
        }
        start.countDown();
        List<MvcTestResult> results = new ArrayList<>();
        for (Future<MvcTestResult> f : futures) results.add(f.get());
        pool.shutdown();

        List<MvcTestResult> ok = results.stream().filter(r -> r.getResponse().getStatus() == 200).toList();
        assertThat(ok).hasSize(1);
        assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 401)).hasSize(n - 1);
        assertThat(refresh(refreshToken(ok.get(0)))).hasStatus(401);
    }
}
