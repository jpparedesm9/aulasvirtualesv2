package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.QuoteRequest;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.CreateIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.IntentCreated;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.IntentView;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.Payer;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.RecordingPurposeHandler;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Creación de pedidos de pago (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.2, §4.4 y §5): el importe lo fija el servidor,
 * los datos personales del pagador no se guardan y los errores del consumidor del propósito se propagan. Los pedidos son de la institución
 * {@link #t} y caen con ella al terminar la prueba ({@code ON DELETE CASCADE}).
 */
class IntentServiceTest extends BillingTestSupport {

    private static final String ID = "1710034065";
    private static final String NAME = "Maria Fernanda Zambrano";
    private static final String PHONE = "0991234567";
    private static final String ADDRESS = "Av. Siempre Viva 742";
    private static final String EMAIL = "maria.zambrano@pagador.test";

    @Autowired IntentService service;
    @Autowired PaymentIntentStore intents;
    @Autowired IdentificationHasher hasher;
    @Autowired RecordingPurposeHandler handler;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUpPagoPlux() {
        PagoPluxTestSettings.configure(settings, rootId);
        handler.reset();
        handler.arm("PLAN", 2500);
    }

    @AfterEach
    void tearDownPagoPlux() {
        handler.reset();
        PagoPluxTestSettings.clear(settings, rootId);
    }

    private static Payer payer(String identification) { return new Payer(identification, NAME, PHONE, ADDRESS, EMAIL); }

    private CreateIntent cmd(String purpose, String ref, Payer payer) { return new CreateIntent(t.tenantId(), t.adminUserId(), purpose, ref, payer); }

    private CreateIntent cmd() { return cmd("PLAN", "BASIC:MONTHLY", payer(ID)); }

    private long intentCount() { return superuserCount("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "'"); }

    private static void assertFails(Runnable action, ErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    void createsPendingIntentWithServerAmount() {
        Instant before = Instant.now();

        IntentCreated created = service.create(cmd());

        Intent i = intents.byId(created.intentId()).orElseThrow();
        assertThat(i.status()).isEqualTo("PENDING");
        assertThat(i.tenantId()).isEqualTo(t.tenantId());
        assertThat(i.payerUserId()).isEqualTo(t.adminUserId());
        assertThat(i.purpose()).isEqualTo("PLAN");
        assertThat(i.purposeRef()).isEqualTo("BASIC:MONTHLY");
        // el importe es el de la cotización del consumidor: el comando no lleva importe alguno
        assertThat(i.amountCents()).isEqualTo(2500);
        assertThat(i.base0Cents()).isEqualTo(2500);
        assertThat(i.base12Cents()).isZero();
        assertThat(i.transactionId()).isNull();
        assertThat(i.expiresAt()).isBetween(before.plus(Duration.ofMinutes(119)), Instant.now().plus(Duration.ofMinutes(121)));
        assertThat(handler.quotes()).containsExactly(new QuoteRequest(t.tenantId(), t.adminUserId(), "PLAN", "BASIC:MONTHLY"));
        assertThat(created.environment()).isEqualTo("sandbox");
    }

    @Test
    void dataHasPayboxKeysAndSanitizedDescription() {
        IntentCreated created = service.create(cmd());

        Map<String, Object> data = created.data();
        assertThat(data).containsOnlyKeys("PayboxRemail", "PayboxSendmail", "PayboxRename", "PayboxSendname", "PayboxBase0", "PayboxBase12",
                "PayboxDescription", "PayboxProduction", "PayboxEnvironment", "PayboxLanguage", "PayboxPagoPlux", "PayboxDirection",
                "PayBoxClientPhone", "PayBoxClientIdentification", "PayboxRecurrent");
        assertThat(data).containsEntry("PayboxRemail", PagoPluxTestSettings.ESTABLISHMENT_EMAIL)
                .containsEntry("PayboxRename", PagoPluxTestSettings.ESTABLISHMENT_NAME)
                .containsEntry("PayboxSendmail", EMAIL).containsEntry("PayboxSendname", NAME)
                .containsEntry("PayboxDirection", ADDRESS).containsEntry("PayBoxClientPhone", PHONE).containsEntry("PayBoxClientIdentification", ID)
                .containsEntry("PayboxBase0", "25.00").containsEntry("PayboxBase12", "0.00")
                .containsEntry("PayboxProduction", false).containsEntry("PayboxEnvironment", "sandbox")
                .containsEntry("PayboxLanguage", "es").containsEntry("PayboxPagoPlux", true).containsEntry("PayboxRecurrent", false);
        // la descripción del consumidor lleva & y =; al Paybox llega sin ellos, y es la misma que se guarda
        String description = (String) data.get("PayboxDescription");
        assertThat(description).isEqualTo("Compra de prueba test1").doesNotContain("&").doesNotContain("=");
        assertThat(intents.byId(created.intentId()).orElseThrow().description()).isEqualTo(description);
        assertThat(created.scripts().jquery()).isEqualTo("https://code.jquery.com/jquery-3.4.1.min.js");
        assertThat(created.scripts().paybox()).isEqualTo("https://sandbox-paybox.pagoplux.com/paybox/index_angular.js");
    }

    @Test
    void productionModeUsesTheProductionPaybox() {
        settings.update(rootId, Map.of(SettingKeys.PAGOPLUX_MODE, "prod"));

        IntentCreated created = service.create(cmd());

        assertThat(created.environment()).isEqualTo("prod");
        assertThat(created.data()).containsEntry("PayboxProduction", true).containsEntry("PayboxEnvironment", "prod");
        assertThat(created.scripts().paybox()).isEqualTo("https://paybox.pagoplux.com/paybox/index_angular.js");
    }

    @Test
    void descriptionThatSanitizesToNothingFallsBackToTheBrandName() {
        handler.arm("PLAN", 2500, "&= =&");

        IntentCreated created = service.create(cmd());

        assertThat(created.data()).containsEntry("PayboxDescription", "Aulas Virtuales");
        assertThat(intents.byId(created.intentId()).orElseThrow().description()).isEqualTo("Aulas Virtuales");
    }

    @Test
    void dataSplitsByTaxMode() {
        IntentCreated base0 = service.create(cmd());
        assertThat(base0.data()).containsEntry("PayboxBase0", "25.00").containsEntry("PayboxBase12", "0.00");

        settings.update(rootId, Map.of(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE12"));
        IntentCreated base12 = service.create(cmd());

        assertThat(base12.data()).containsEntry("PayboxBase0", "0.00").containsEntry("PayboxBase12", "25.00");
        Intent i = intents.byId(base12.intentId()).orElseThrow();
        assertThat(i.base0Cents()).isZero();
        assertThat(i.base12Cents()).isEqualTo(2500);
    }

    @Test
    void rejectsInvalidIdentification() {
        assertFails(() -> service.create(cmd("PLAN", "BASIC:MONTHLY", payer("1710034066"))), ErrorCode.VALIDATION);
        assertFails(() -> service.create(cmd("PLAN", "BASIC:MONTHLY", payer("no-es-una-cedula"))), ErrorCode.VALIDATION);

        assertThat(intentCount()).isZero();
        // ni siquiera se cotizó: la validación va antes que el consumidor
        assertThat(handler.quotes()).isEmpty();
    }

    @Test
    void identificationIsNormalizedBeforeValidatingAndHashing() {
        IntentCreated created = service.create(cmd("PLAN", "BASIC:MONTHLY", payer(" 171003-4065 ")));

        assertThat(created.data()).containsEntry("PayBoxClientIdentification", ID);
        assertThat(intents.byId(created.intentId()).orElseThrow().payerIdHash()).isEqualTo(hasher.hash(ID));
    }

    @Test
    void rejectsWhenDisabled() {
        PagoPluxTestSettings.clear(settings, rootId);

        assertThatThrownBy(() -> service.create(cmd())).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.PAGOPLUX_NOT_CONFIGURED);
            assertThat(e.code().status().value()).isEqualTo(503);
        });
        assertThat(intentCount()).isZero();
        assertThat(handler.quotes()).isEmpty();
    }

    @Test
    void rejectsWhenSwitchedOffEvenIfConfigurationIsComplete() {
        settings.update(rootId, Map.of(SettingKeys.PAGOPLUX_ENABLED, "false"));

        assertFails(() -> service.create(cmd()), ErrorCode.PAGOPLUX_NOT_CONFIGURED);
    }

    @Test
    void rejectsAPurposeNobodyHandles() {
        assertFails(() -> service.create(cmd("PACK", "AI_100", payer(ID))), ErrorCode.VALIDATION);

        assertThat(intentCount()).isZero();
    }

    @Test
    void neverStoresPersonalData() {
        IntentCreated created = service.create(cmd());

        Intent i = intents.byId(created.intentId()).orElseThrow();
        // la fila completa, columna por columna: ni nombre, ni teléfono, ni dirección, ni correo, ni la identificación en claro
        String row = jdbc.queryForObject("SELECT to_jsonb(p)::text FROM payment_intent p WHERE p.id = ?", String.class, created.intentId());
        assertThat(row).doesNotContain(NAME).doesNotContain("Zambrano").doesNotContain(PHONE).doesNotContain(ADDRESS).doesNotContain(EMAIL).doesNotContain(ID);
        assertThat(i.payerIdHash()).isNotEqualTo(ID).isEqualTo(hasher.hash(ID)).hasSize(64);
    }

    @Test
    void propagatesQuoteConflict() {
        handler.failQuoteWith(new DomainException(ErrorCode.BILLING_STATE));

        assertThatThrownBy(() -> service.create(cmd())).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.BILLING_STATE);
            assertThat(e.code().status().value()).isEqualTo(409);
        });
        assertThat(intentCount()).isZero();
    }

    @Test
    void propagatesQuoteNotFound() {
        handler.failQuoteWith(new DomainException(ErrorCode.NOT_FOUND));

        assertFails(() -> service.create(cmd()), ErrorCode.NOT_FOUND);
        assertThat(intentCount()).isZero();
    }

    @Test
    void statusIsReadOnlyInTheIntentsOwnTenant() {
        IntentCreated created = service.create(cmd());

        IntentView view = service.status(t.tenantId(), created.intentId());

        assertThat(view).isEqualTo(new IntentView(created.intentId(), "PENDING", "PLAN", null));
        assertFails(() -> service.status(UUID.randomUUID(), created.intentId()), ErrorCode.NOT_FOUND);
        assertFails(() -> service.status(t.tenantId(), UUID.randomUUID()), ErrorCode.NOT_FOUND);
    }
}
