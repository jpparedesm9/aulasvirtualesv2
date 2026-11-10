package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.SecretBox;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalTestSupport;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class PlatformWithdrawalControllerTest extends WithdrawalTestSupport {

    @Autowired SecretBox box;

    private String requestBank(long cents) {
        MvcTestResult r = requestWithdrawal(cents, "BANK", BANK_DEST);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        return TenantApi.json(r, "$.id");
    }

    /** Referencia única por ejecución: {@code withdrawal_paid_reference} es global y la tabla es compartida por toda la suite. */
    private static String ref(String prefix) { return prefix + "-" + UUID.randomUUID().toString().substring(0, 8); }

    /** Entradas de auditoría con esa acción que mencionan el retiro (la tabla es compartida por toda la suite). */
    private long audited(String action, String withdrawalId) {
        List<Map<String, Object>> entries = JsonPath.read(TenantApi.body(platformGet("/api/platform/audit?limit=200")), "$");
        return entries.stream().filter(e -> action.equals(e.get("action")) && String.valueOf(e.get("detail")).contains(withdrawalId)).count();
    }

    private long events(String withdrawalId, String action) {
        return jdbc().sql("SELECT count(*) FROM withdrawal_event WHERE withdrawal_id = :w AND action = :a AND actor_kind = 'PLATFORM_USER' AND actor_id = :r")
                .param("w", UUID.fromString(withdrawalId)).param("a", action).param("r", rootId).query(Long.class).single();
    }

    @Test
    void listFiltersAndMarksANegativeBalance() {
        credit(t.tenantId(), 10_000);
        String id = requestBank(10_000);
        MvcTestResult all = platformGet("/api/platform/withdrawals?tenantId=" + t.tenantId());
        assertThat(all.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(all)).contains(id).contains("\"tenantSlug\":\"" + t.slug() + "\"").contains("\"tenantAvailableCents\":0")
                .doesNotContain(ACCOUNT).doesNotContain(DOCUMENT);
        assertThat(TenantApi.body(platformGet("/api/platform/withdrawals?status=PAID&tenantId=" + t.tenantId()))).doesNotContain(id);
        assertThat(platformGet("/api/platform/withdrawals?status=NOPE").getResponse().getStatus()).isEqualTo(422);
        platformPost("/api/platform/withdrawals/" + id + "/approve", "{}");
        platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"" + ref("PP-L1") + "\"}");
        credit(t.tenantId(), -3_000);   // reembolso posterior al pago (Review Focus 5)
        assertThat(TenantApi.body(platformGet("/api/platform/withdrawals?status=PAID&tenantId=" + t.tenantId()))).contains("\"tenantAvailableCents\":-3000");
    }

    @Test
    void approveWithANegativeBalanceIsATypedConflictWithTheFormattedAmount() {
        credit(t.tenantId(), 5_000);
        String id = requestBank(5_000);
        credit(t.tenantId(), -600);
        MvcTestResult r = platformPost("/api/platform/withdrawals/" + id + "/approve", "{}");
        assertThat(r.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("WITHDRAWAL_BALANCE_NEGATIVE");
        assertThat(TenantApi.<Integer>json(r, "$.availableCents")).isEqualTo(-600);
        assertThat(TenantApi.<String>json(r, "$.detail")).contains("6.00").doesNotContain("{0}");
    }

    @Test
    void pagingIsBounded() {
        credit(t.tenantId(), 10_000);
        String id = requestBank(10_000);
        String base = "/api/platform/withdrawals?tenantId=" + t.tenantId();
        assertThat(TenantApi.<List<Object>>json(platformGet(base + "&page=-5&size=0"), "$")).hasSize(1);   // page 0, size 1
        assertThat(TenantApi.body(platformGet(base + "&page=-5&size=0"))).contains(id);
        assertThat(platformGet(base + "&page=2147483647&size=100000").getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<List<Object>>json(platformGet("/api/platform/withdrawals?size=100000"), "$").size()).isLessThanOrEqualTo(100);
    }

    @Test
    void detailDecryptsAndAuditsEveryReadWithoutTheData() {
        credit(t.tenantId(), 10_000);
        String id = requestBank(10_000);
        MvcTestResult d = platformGet("/api/platform/withdrawals/" + id);
        assertThat(d.getResponse().getStatus()).isEqualTo(200);
        assertThat(d.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(TenantApi.<String>json(d, "$.destination.accountNumber")).isEqualTo(ACCOUNT);
        assertThat(TenantApi.<String>json(d, "$.destination.documentId")).isEqualTo(DOCUMENT);
        assertThat(TenantApi.<String>json(d, "$.events[0].action")).isEqualTo("REQUESTED");
        assertThat(TenantApi.<Integer>json(d, "$.tenantPendingCents")).isZero();
        platformGet("/api/platform/withdrawals/" + id);
        assertThat(audited("withdrawal.destination.read", id)).isEqualTo(2);
        assertThat(events(id, "DESTINATION_READ")).isEqualTo(2);   // F7: también en el historial del retiro, con la persona real
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=200"))).doesNotContain(ACCOUNT).doesNotContain(DOCUMENT);
        assertThat(jdbc().sql("SELECT count(*) FROM withdrawal_event WHERE withdrawal_id = :w AND (detail LIKE :a OR detail LIKE :d)")
                .param("w", UUID.fromString(id)).param("a", "%" + ACCOUNT + "%").param("d", "%" + DOCUMENT + "%").query(Long.class).single()).isZero();
        assertThat(platformGet("/api/platform/withdrawals/" + UUID.randomUUID()).getResponse().getStatus()).isEqualTo(404);
        // la vista de la institución sigue sin el destino en claro
        assertThat(TenantApi.body(api.get(admin, "/api/tenant/withdrawals"))).doesNotContain(ACCOUNT).doesNotContain(DOCUMENT);
    }

    /**
     * F1: un destino que no se abre (otra clave, otro contexto, dato alterado) no bloquea el retiro: el detalle responde 200 sin el
     * destino y con la marca, la lectura queda registrada como «unreadable» y el rechazo devuelve el bruto una sola vez.
     */
    @Test
    void anUnreadableDestinationStillShowsTheDetailAndTheWithdrawalCanBeRejectedOnce() {
        credit(t.tenantId(), 10_000);
        String id = requestBank(10_000);
        platformPost("/api/platform/withdrawals/" + id + "/approve", "{}");
        // sellado con otro contexto (como con otra clave): open() falla
        byte[] foreign = box.seal("withdrawal:" + UUID.randomUUID() + ":" + id, "{\"method\":\"BANK\",\"accountNumber\":\"" + ACCOUNT + "\"}");
        jdbc().sql("UPDATE withdrawal SET destination_enc = :e WHERE id = :id").param("e", foreign).param("id", UUID.fromString(id)).update();
        MvcTestResult d = platformGet("/api/platform/withdrawals/" + id);
        assertThat(d.getResponse().getStatus()).isEqualTo(200);
        assertThat(d.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(TenantApi.body(d)).contains("\"destination\":null").contains("\"destinationReadable\":false")
                .contains("\"destinationIssue\":\"DESTINATION_UNREADABLE\"").doesNotContain(ACCOUNT)
                .doesNotContainIgnoringCase("decrypt").doesNotContainIgnoringCase("exception").doesNotContainIgnoringCase("tampered");
        assertThat(TenantApi.<String>json(d, "$.withdrawal.status")).isEqualTo("APPROVED");
        assertThat(TenantApi.<List<String>>json(d, "$.events[*].action")).contains("REQUESTED", "APPROVED");
        assertThat(jdbc().sql("SELECT count(*) FROM withdrawal_event WHERE withdrawal_id = :w AND action = 'DESTINATION_READ' AND detail = 'unreadable'")
                .param("w", UUID.fromString(id)).query(Long.class).single()).isEqualTo(1);
        assertThat(audited("withdrawal.destination.read", id)).isEqualTo(1);
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=200"))).contains("withdrawal=" + id + " tenant=" + t.tenantId() + " unreadable");
        // el rechazo libera el bruto exactamente una vez, también repetido
        assertThat(TenantApi.<String>json(platformPost("/api/platform/withdrawals/" + id + "/reject", "{\"reason\":\"Destino ilegible\"}"), "$.status"))
                .isEqualTo("REJECTED");
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/reject", "{\"reason\":\"Destino ilegible\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(ledgerCount(UUID.fromString(id), "ADJUSTMENT")).isEqualTo(1);
        assertThat(tenantBalance.of(t.tenantId()).availableCents()).isEqualTo(10_000);
    }

    @Test
    void approveRejectAndPaidAreIdempotentAndAuditedOnceEach() {
        credit(t.tenantId(), 20_000);
        String id = requestBank(10_000);
        assertThat(TenantApi.<String>json(platformPost("/api/platform/withdrawals/" + id + "/approve", "{}"), "$.status")).isEqualTo("APPROVED");
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/approve", "{}").getResponse().getStatus()).isEqualTo(200);
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\" \"}").getResponse().getStatus()).isEqualTo(422);
        String reference = ref("PP-77");
        assertThat(TenantApi.<String>json(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"" + reference + "\"}"), "$.status")).isEqualTo("PAID");
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"" + reference + "\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"" + ref("PP-78") + "\"}").getResponse().getStatus()).isEqualTo(409);
        String second = requestBank(5_000);
        assertThat(platformPost("/api/platform/withdrawals/" + second + "/reject", "{\"reason\":\"\"}").getResponse().getStatus()).isEqualTo(422);
        MvcTestResult rej = platformPost("/api/platform/withdrawals/" + second + "/reject", "{\"reason\":\"La cuenta no coincide con el titular\"}");
        assertThat(TenantApi.<String>json(rej, "$.status")).isEqualTo("REJECTED");
        assertThat(audited("withdrawal.approve", id)).isEqualTo(1);
        assertThat(audited("withdrawal.paid", id)).isEqualTo(1);
        assertThat(audited("withdrawal.reject", second)).isEqualTo(1);
        assertThat(events(id, "APPROVED")).isEqualTo(1);   // el actor es la persona autenticada del portal
        assertThat(events(id, "PAID")).isEqualTo(1);
        assertThat(events(second, "REJECTED")).isEqualTo(1);
        assertThat(platformPost("/api/platform/withdrawals/" + UUID.randomUUID() + "/approve", "{}").getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void referenceAndReasonAreTrimmedAndRejectControlCharacters() {
        credit(t.tenantId(), 20_000);
        String id = requestBank(10_000);
        for (String bad : List.of("La cuenta\\nno coincide", "Motivo\\u0007", "Motivo\\u2028oculto", "\\u202Eodnum")) {
            assertThat(platformPost("/api/platform/withdrawals/" + id + "/reject", "{\"reason\":\"" + bad + "\"}").getResponse().getStatus())
                    .as(bad).isEqualTo(422);
        }
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/reject", "{\"reason\":\"" + "x".repeat(501) + "\"}").getResponse().getStatus()).isEqualTo(422);
        platformPost("/api/platform/withdrawals/" + id + "/approve", "{}");
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"PP-1\\r\\nX-Injected: 1\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"PP\\t1\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"" + "R".repeat(121) + "\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(withdrawals.byId(UUID.fromString(id)).orElseThrow().status().name()).isEqualTo("APPROVED");
        String reference = ref("trf");
        MvcTestResult ok = platformPost("/api/platform/withdrawals/" + id + "/paid", "{\"reference\":\"  " + reference + "  \"}");
        assertThat(TenantApi.<String>json(ok, "$.paidReference")).isEqualTo(reference.toUpperCase(java.util.Locale.ROOT));   // F4: normalizada
    }

    /** F4: «abc-123» después de «ABC-123» en otro retiro es 409 reference-taken. */
    @Test
    void aReferenceDifferingOnlyInCaseIsAlreadyTaken() {
        credit(t.tenantId(), 20_000);
        String first = requestBank(5_000);
        platformPost("/api/platform/withdrawals/" + first + "/approve", "{}");
        String reference = ref("ABC");
        assertThat(platformPost("/api/platform/withdrawals/" + first + "/paid", "{\"reference\":\"" + reference + "\"}").getResponse().getStatus()).isEqualTo(200);
        String second = requestBank(5_000);
        platformPost("/api/platform/withdrawals/" + second + "/approve", "{}");
        MvcTestResult taken = platformPost("/api/platform/withdrawals/" + second + "/paid", "{\"reference\":\"" + reference.toLowerCase(java.util.Locale.ROOT) + "\"}");
        assertThat(taken.getResponse().getStatus()).isEqualTo(409);
        assertThat(TenantApi.<String>json(taken, "$.code")).isEqualTo("CONFLICT");
        assertThat(withdrawals.byId(UUID.fromString(second)).orElseThrow().status().name()).isEqualTo("APPROVED");
    }

    @Test
    void countsFeedThePortalBadge() {
        int before = TenantApi.<Integer>json(platformGet("/api/platform/withdrawals/counts"), "$.requested");
        credit(t.tenantId(), 10_000);
        String id = requestBank(10_000);
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/withdrawals/counts"), "$.requested")).isEqualTo(before + 1);
        platformPost("/api/platform/withdrawals/" + id + "/approve", "{}");
        assertThat(TenantApi.<Integer>json(platformGet("/api/platform/withdrawals/counts"), "$.requested")).isEqualTo(before);
    }

    @Test
    void institutionTokensCannotUseThePortalApi() {
        int status = mvc.get().uri("/api/platform/withdrawals").header("Host", PLATFORM_HOST).header("Authorization", "Bearer " + admin)
                .exchange().getResponse().getStatus();
        assertThat(status).isIn(401, 403);
        credit(t.tenantId(), 10_000);
        String id = requestBank(10_000);
        // en el host de la institución, con su token: ni la cola, ni el detalle descifrado, ni las acciones
        assertThat(api.get(admin, "/api/platform/withdrawals").getResponse().getStatus()).isIn(401, 403);
        assertThat(api.get(admin, "/api/platform/withdrawals/" + id).getResponse().getStatus()).isIn(401, 403);
        assertThat(api.post(admin, "/api/platform/withdrawals/" + id + "/approve", "{}").getResponse().getStatus()).isIn(401, 403);
        assertThat(withdrawals.byId(UUID.fromString(id)).orElseThrow().status().name()).isEqualTo("REQUESTED");
        assertThat(jdbc().sql("SELECT count(*) FROM withdrawal_event WHERE withdrawal_id = :w AND action = 'DESTINATION_READ'")
                .param("w", UUID.fromString(id)).query(Long.class).single()).isZero();
    }
}
