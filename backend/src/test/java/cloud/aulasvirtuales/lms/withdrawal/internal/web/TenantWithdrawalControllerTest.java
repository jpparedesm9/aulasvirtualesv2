package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalTestSupport;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@ExtendWith(OutputCaptureExtension.class)
class TenantWithdrawalControllerTest extends WithdrawalTestSupport {

    @Test
    void summaryShowsBalanceMinimumCommissionAndTheProcessingNotice() {
        credit(t.tenantId(), 10_000);
        credit(t.tenantId(), 2_000, Instant.now().plusSeconds(86_400));
        MvcTestResult r = api.get(admin, "/api/tenant/withdrawals/summary");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<Integer>json(r, "$.availableCents")).isEqualTo(10_000);
        assertThat(TenantApi.<Integer>json(r, "$.pendingCents")).isEqualTo(2_000);
        assertThat(TenantApi.<Integer>json(r, "$.minCents")).isEqualTo(2_000);
        assertThat(TenantApi.<Integer>json(r, "$.commissionPct")).isZero();
        assertThat(TenantApi.<Integer>json(r, "$.processingHours")).isEqualTo(24);
        assertThat(TenantApi.body(r)).contains("\"open\":null");
    }

    @Test
    void tenantApiOnlyEverShowsTheHintAndNothingIsLogged(CapturedOutput output) {
        credit(t.tenantId(), 10_000);
        MvcTestResult created = requestWithdrawal(10_000, "BANK", BANK_DEST);
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.<Integer>json(created, "$.netCents")).isEqualTo(10_000);
        assertThat(TenantApi.<String>json(created, "$.destinationHint")).endsWith(" 5566");
        for (MvcTestResult r : List.of(created, api.get(admin, "/api/tenant/withdrawals"), api.get(admin, "/api/tenant/withdrawals/summary"))) {
            assertThat(TenantApi.body(r)).doesNotContain(ACCOUNT).doesNotContain("2201 3344").doesNotContain(DOCUMENT)
                    .doesNotContain("Instituto Andino").doesNotContain("destinationEnc");
        }
        // una petición inválida con los mismos datos tampoco los deja en los logs ni en la respuesta
        MvcTestResult invalid = requestWithdrawal(10_000, "BANK", BANK_DEST.replace("SAVINGS", "CREDIT"));
        assertThat(invalid.getResponse().getStatus()).isEqualTo(422);
        assertThat(TenantApi.body(invalid)).doesNotContain(ACCOUNT).doesNotContain("2201 3344").doesNotContain(DOCUMENT).doesNotContain("Instituto Andino")
                .doesNotContain("CREDIT");
        // un cuerpo con la validación de Bean Validation (campo demasiado largo) tampoco devuelve el valor
        String longAccount = "9".repeat(80);
        MvcTestResult tooLong = requestWithdrawal(5_000, "BANK", BANK_DEST.replace("2201 3344 5566", longAccount));
        assertThat(tooLong.getResponse().getStatus()).isEqualTo(422);
        assertThat(TenantApi.body(tooLong)).doesNotContain(longAccount);
        assertThat(output.getAll()).doesNotContain(ACCOUNT).doesNotContain("2201 3344 5566").doesNotContain(DOCUMENT).doesNotContain("Instituto Andino")
                .doesNotContain(longAccount);
    }

    /** F2: la dirección de PayPal válida más larga se acepta (antes, la pista violaba el CHECK ≤ 80 y salía un 409 genérico). */
    @Test
    void theLongestValidPayPalAddressIsAcceptedWithAShortHint(CapturedOutput output) {
        credit(t.tenantId(), 10_000);
        String email = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(53) + ".com";
        MvcTestResult r = requestWithdrawal(5_000, "PAYPAL", "{\"paypalEmail\":\"" + email + "\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.<String>json(r, "$.destinationHint").length()).isLessThanOrEqualTo(80);
        assertThat(TenantApi.body(r)).doesNotContain(email);
        assertThat(output.getAll()).doesNotContain(email).doesNotContain("Failing row contains");
    }

    @Test
    void invalidBodiesAreUnprocessableAndWriteNothing() {
        credit(t.tenantId(), 10_000);
        assertThat(requestWithdrawal(0, "PAYPAL", PAYPAL_DEST).getResponse().getStatus()).isEqualTo(422);
        assertThat(requestWithdrawal(100_000_001L, "PAYPAL", PAYPAL_DEST).getResponse().getStatus()).isEqualTo(422);
        assertThat(requestWithdrawal(5_000, "PAYPAL", "{\"paypalEmail\":\"no-es-correo\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(requestWithdrawal(5_000, "BANK", "{\"holderName\":\"Ana Pérez\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(api.post(admin, "/api/tenant/withdrawals", "{\"amountCents\":5000,\"method\":\"PAYPAL\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(withdrawals.ofTenant(t.tenantId(), 0, 20)).isEmpty();
    }

    @Test
    void domainErrorsCarryTheAmounts() {
        credit(t.tenantId(), 5_000);
        MvcTestResult low = requestWithdrawal(1_000, "PAYPAL", PAYPAL_DEST);
        assertThat(low.getResponse().getStatus()).isEqualTo(422);
        assertThat(TenantApi.body(low)).contains("WITHDRAWAL_BELOW_MIN").contains("\"minCents\":2000");
        MvcTestResult high = requestWithdrawal(6_000, "PAYPAL", PAYPAL_DEST);
        assertThat(high.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(high)).contains("WITHDRAWAL_INSUFFICIENT").contains("\"availableCents\":5000");
        assertThat(requestWithdrawal(5_000, "PAYPAL", PAYPAL_DEST).getResponse().getStatus()).isEqualTo(201);
        MvcTestResult again = requestWithdrawal(2_000, "PAYPAL", PAYPAL_DEST);
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.body(again)).contains("WITHDRAWAL_OPEN");
    }

    /**
     * F3: la solicitud confirma la comisión que la vista previa mostró. Si el superadmin la cambió entretanto, 409 tipado con la comisión
     * y el mínimo vigentes, y no se reserva nada; sin la comisión esperada, 422.
     */
    @Test
    void aCommissionChangedSinceThePreviewIsATypedConflictAndReservesNothing() {
        credit(t.tenantId(), 10_000);
        setCommission(15);   // un ajuste antiguo guardado: los retiros ya no lo leen
        MvcTestResult stale = requestWithdrawal(5_000, BigDecimal.TEN, "PAYPAL", PAYPAL_DEST);
        assertThat(stale.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(stale, "$.code")).isEqualTo("WITHDRAWAL_TERMS_CHANGED");
        assertThat(TenantApi.<Integer>json(stale, "$.commissionPct")).isZero();
        assertThat(TenantApi.<Integer>json(stale, "$.minCents")).isEqualTo(2_000);
        assertThat(requestWithdrawal(5_000, null, "PAYPAL", PAYPAL_DEST).getResponse().getStatus()).isEqualTo(422);
        assertThat(withdrawals.ofTenant(t.tenantId(), 0, 20)).isEmpty();
        assertThat(ledgerSum(t.tenantId())).isEqualTo(10_000);
        MvcTestResult ok = requestWithdrawal(5_000, new BigDecimal("0.0"), "PAYPAL", PAYPAL_DEST);
        assertThat(ok.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.<Integer>json(ok, "$.commissionCents")).isZero();
    }

    @Test
    void cancelThroughTheApiIsIdempotentAndScopedToTheTenant() {
        credit(t.tenantId(), 10_000);
        String id = TenantApi.json(requestWithdrawal(10_000, "PAYPAL", PAYPAL_DEST), "$.id");
        MvcTestResult c = api.post(admin, "/api/tenant/withdrawals/" + id + "/cancel", "{}");
        assertThat(c.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<String>json(c, "$.status")).isEqualTo("CANCELLED");
        assertThat(api.post(admin, "/api/tenant/withdrawals/" + id + "/cancel", "{}").getResponse().getStatus()).isEqualTo(200);
        TestFixtures.ProvisionedTenant other = provision("wdc");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.post(otherAdmin, "/api/tenant/withdrawals/" + id + "/cancel", "{}").getResponse().getStatus()).isEqualTo(404);
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/withdrawals/summary"), "$.availableCents")).isEqualTo(10_000);
        assertThat(TenantApi.<List<String>>json(api.get(admin, "/api/tenant/withdrawals"), "$[*].status")).containsExactly("CANCELLED");
        // la otra institución no ve el retiro en su historial ni en su resumen
        assertThat(TenantApi.<List<String>>json(otherApi.get(otherAdmin, "/api/tenant/withdrawals"), "$[*].status")).isEmpty();
    }

    @Test
    void historyPagingIsBounded() {
        credit(t.tenantId(), 10_000);
        assertThat(requestWithdrawal(5_000, "PAYPAL", PAYPAL_DEST).getResponse().getStatus()).isEqualTo(201);
        // tamaños y páginas fuera de rango se acotan, nunca provocan un 500
        for (String q : List.of("?page=-5&size=0", "?page=2147483647&size=2147483647", "?size=-1", "?page=0&size=1000")) {
            assertThat(api.get(admin, "/api/tenant/withdrawals" + q).getResponse().getStatus()).as(q).isEqualTo(200);
        }
        assertThat(TenantApi.<List<String>>json(api.get(admin, "/api/tenant/withdrawals?page=-5&size=0"), "$[*].id")).hasSize(1);
        assertThat(TenantApi.<List<String>>json(api.get(admin, "/api/tenant/withdrawals?page=2147483647&size=2147483647"), "$[*].id")).isEmpty();
    }

    @Test
    void requiresWithdrawalManage() {
        api.createUser(admin, "plain1");
        String plain = api.login("plain1@" + t.host().split("\\.")[0] + ".test", "ClaveUser123");
        assertThat(api.get(plain, "/api/tenant/withdrawals/summary").getResponse().getStatus()).isEqualTo(403);
        // cuerpo válido: con uno inválido la validación de argumentos (422) iría antes que @PreAuthorize
        assertThat(api.post(plain, "/api/tenant/withdrawals", "{\"amountCents\":5000,\"expectedCommissionPct\":10,\"method\":\"PAYPAL\",\"destination\":" + PAYPAL_DEST + "}")
                .getResponse().getStatus()).isEqualTo(403);
        assertThat(api.get(null, "/api/tenant/withdrawals/summary").getResponse().getStatus()).isEqualTo(401);
    }
}
