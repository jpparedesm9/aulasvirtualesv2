package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalTestSupport;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformLedgerControllerTest extends WithdrawalTestSupport {

    private String url(UUID tenantId) { return "/api/platform/billing/tenants/" + tenantId + "/ledger-adjustments"; }

    private MvcTestResult adjust(long cents, String note) {
        return platformPost(url(t.tenantId()), "{\"amountCents\":" + cents + ",\"note\":\"" + note + "\"}");
    }

    private long audited(String marker) {
        List<Map<String, Object>> entries = JsonPath.read(TenantApi.body(platformGet("/api/platform/audit?limit=200")), "$");
        return entries.stream().filter(e -> "billing.ledger.adjust".equals(e.get("action")) && String.valueOf(e.get("detail")).contains(marker)).count();
    }

    @Test
    void adjustmentChangesTheBalanceAtOnceAndIsAudited() {
        credit(t.tenantId(), 1_000);
        String note = "Correccion " + UUID.randomUUID();
        MvcTestResult r = adjust(2_500, note);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.<String>json(r, "$.id")).isNotBlank();
        assertThat(TenantApi.<Integer>json(r, "$.availableCents")).isEqualTo(3_500);
        assertThat(TenantApi.<Integer>json(r, "$.pendingCents")).isZero();
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(3_500);
        assertThat(audited(note)).isEqualTo(1);
        assertThat(audited("amountCents=2500")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void negativeAdjustmentIsAllowed() {
        credit(t.tenantId(), 1_000);
        MvcTestResult r = adjust(-2_500, "Cobro duplicado");
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.<Integer>json(r, "$.availableCents")).isEqualTo(-1_500);
    }

    @Test
    void zeroAmountOrBlankNoteOrNoteOver500Is422() {
        assertThat(adjust(0, "x").getResponse().getStatus()).isEqualTo(422);
        assertThat(adjust(100, "   ").getResponse().getStatus()).isEqualTo(422);
        assertThat(adjust(100, "x".repeat(501)).getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost(url(t.tenantId()), "{\"amountCents\":100}").getResponse().getStatus()).isEqualTo(422);
        assertThat(ledgerSum(t.tenantId())).isZero();
    }

    @Test
    void amountBeyondTenMillionCentsIs422() {
        assertThat(adjust(10_000_001, "Demasiado").getResponse().getStatus()).isEqualTo(422);
        assertThat(adjust(-10_000_001, "Demasiado").getResponse().getStatus()).isEqualTo(422);
        assertThat(adjust(10_000_000, "En el limite").getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void unknownTenantIs404() {
        assertThat(platformPost(url(UUID.randomUUID()), "{\"amountCents\":100,\"note\":\"x\"}").getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void tenantUserIsForbidden() {
        int status = api.post(admin, url(t.tenantId()), "{\"amountCents\":100,\"note\":\"x\"}").getResponse().getStatus();
        assertThat(status).isIn(401, 403);
        assertThat(ledgerSum(t.tenantId())).isZero();
    }
}
