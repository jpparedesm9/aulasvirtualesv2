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
import java.util.LinkedHashMap;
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
    @Autowired SettlementService settlement;
    @Autowired PaymentIntentStore intents;
    @Autowired IdentificationHasher hasher;
    @Autowired RecordingPurposeHandler handler;
    @Autowired JdbcTemplate jdbc;
    @Autowired PagoPluxProperties props;

    @BeforeEach
    void setUpPagoPlux() {
        PagoPluxTestSettings.configure(settings, rootId);
        handler.reset();
        handler.arm("PLAN", 2500);
        handler.arm("PACK", 1500);
        handler.arm("MEMBERSHIP", 1000);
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

    private long intentCount(UUID tenantId) { return superuserCount("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + tenantId + "'"); }

    /**
     * {@code count} pedidos del propósito creados hace {@code age} (p. ej. {@code '5 minutes'}): lo que ya hay en la base sin pasar por el
     * servicio. Cada uno con su propia referencia: llenan el cupo de la institución sin tocar el de una referencia.
     */
    private void seed(UUID tenantId, String purpose, int count, String age) {
        superuser("""
                INSERT INTO payment_intent (id, tenant_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description, payer_id_hash, status,
                                            expires_at, created_at, updated_at)
                SELECT gen_random_uuid(), '%s', '%s', 'SEED-' || g, 1000, 1000, 0, 'Semilla', 'hash-semilla', 'PENDING', now() + interval '2 hours',
                       now() - interval '%s', now() - interval '%s'
                  FROM generate_series(1, %d) AS g""".formatted(tenantId, purpose, age, age, count));
    }

    private CreateIntent cmdFor(UUID tenantId, UUID userId, String purpose) { return new CreateIntent(tenantId, userId, purpose, "REF", payer(ID)); }

    /** La excepción de dominio que lanza la acción, o {@code null} si no lanza ninguna. */
    private static DomainException rateLimited(Runnable action) {
        try {
            action.run();
            return null;
        } catch (DomainException e) {
            return e;
        }
    }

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
    void aPayerFieldThatIsEmptyAfterSanitizingIsA422WithoutAnIntentOrSpendingTheCap() {
        // el Paybox exige nombre, dirección, teléfono y correo: un dato que se queda sin nada (o un correo sin parte local o sin dominio) tras
        // quitarle lo prohibido se rechaza antes de cotizar, de contar el tope y de escribir; el 9.º de 10 deja un único hueco en el cupo
        seed(t.tenantId(), "PLAN", 9, "5 minutes");
        Map<String, Payer> broken = new LinkedHashMap<>();
        broken.put("payer.name", new Payer(ID, "&=", PHONE, ADDRESS, EMAIL));
        broken.put("payer.address", new Payer(ID, NAME, PHONE, "{}<>", EMAIL));
        broken.put("payer.phone", new Payer(ID, NAME, "&=", ADDRESS, EMAIL));
        broken.put("payer.email", new Payer(ID, NAME, PHONE, ADDRESS, "{}@x.test"));

        // tres intentos por campo (12, más que el cupo de la institución y que el de una referencia): ninguno gasta nada
        for (int attempt = 0; attempt < 3; attempt++) {
            broken.forEach((field, payer) -> assertThatThrownBy(() -> service.create(cmd("PLAN", "BASIC:MONTHLY", payer)))
                    .isInstanceOfSatisfying(DomainException.class, e -> {
                        assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
                        // solo el nombre del campo: ningún valor del pagador viaja en el error
                        assertThat(e.args()).containsExactly(field);
                    }));
        }
        // un correo al que solo le queda un lado de la arroba tampoco sirve
        for (String email : new String[] {"a@{}", "{}@{}", "&", "a b@x.test"}) {
            assertThatThrownBy(() -> service.create(cmd("PLAN", "BASIC:MONTHLY", new Payer(ID, NAME, PHONE, ADDRESS, email))))
                    .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.args()).containsExactly("payer.email"));
        }

        assertThat(handler.quotes()).isEmpty();
        assertThat(intentCount()).isEqualTo(9);
        // el cupo sigue intacto: el pedido válido de la misma referencia cabe
        service.create(cmd());
        assertThat(intentCount()).isEqualTo(10);
    }

    @Test
    void payerFieldsWithRemovedCharactersButContentPassAndTravelSanitized() {
        // nombre, dirección y teléfono se sanean en silencio; el correo no (R9): va aparte, en el test del 422 `payer.email`
        IntentCreated created = service.create(cmd("PLAN", "BASIC:MONTHLY",
                new Payer(ID, "Ríos & Asociados", "099-123=4567", "Av. 6 de Diciembre & Colón", "ana.b@pagador.test")));

        assertThat(created.data()).containsEntry("PayboxSendname", "Ríos Asociados").containsEntry("PayBoxClientPhone", "099-1234567")
                .containsEntry("PayboxDirection", "Av. 6 de Diciembre Colón").containsEntry("PayboxSendmail", "ana.b@pagador.test");
        assertThat(intentCount()).isEqualTo(1);
    }

    @Test
    void anEmailThatSanitizingWouldAlterIsRejectedWith422PayerEmail() {
        // el saneado no corrige el correo en silencio: `o&brien@x.com` llegaría como `obrien@x.com`, que puede ser otro buzón. Si el saneado
        // quitó, colapsó o cortó algo, el correo se rechaza entero, antes de cotizar y de escribir (sin cotización no hay fila ni cupo gastado)
        String tooLong = "e".repeat(250) + "@x.com";   // 256: el saneado lo corta a 254 y lo que queda aún parece un correo
        for (String email : new String[] {"o&brien@x.com", "a=b@x.com", "a@x.com\u200b", "<a>@x.com", "{a}@x.com", "a\u0000b@x.com", tooLong}) {
            assertThatThrownBy(() -> service.create(cmd("PLAN", "BASIC:MONTHLY", new Payer(ID, NAME, PHONE, ADDRESS, email))))
                    .as(email.length() > 60 ? "un correo de " + email.length() + " caracteres" : "correo " + email)
                    .isInstanceOfSatisfying(DomainException.class, e -> {
                        assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
                        // solo el nombre del campo: el correo no viaja en el error
                        assertThat(e.args()).containsExactly("payer.email");
                        assertThat(e.properties()).containsOnlyKeys("field").containsEntry("field", "payer.email");
                    });
        }
        assertThat(handler.quotes()).isEmpty();
        assertThat(intentCount()).isZero();

        // lo que el saneado deja igual pasa y viaja tal cual; los espacios de los extremos no cuentan como una alteración
        String exactly254 = "e".repeat(248) + "@x.com";
        for (String email : new String[] {EMAIL, "ana.perez+cobros@sub.dominio.test", "  " + EMAIL + "\n", exactly254}) {
            IntentCreated created = service.create(cmd("PLAN", "BASIC:MONTHLY", new Payer(ID, NAME, PHONE, ADDRESS, email)));
            assertThat(created.data()).containsEntry("PayboxSendmail", email.strip());
        }
        assertThat(intentCount()).isEqualTo(4);
    }

    @Test
    void establishmentNameCapMatchesTheSettingsValidator() {
        // PayboxDataBuilder corta el nombre del establecimiento donde el ajuste ya lo rechaza: el mismo tope
        String key = SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME;
        settings.validate(key, "n".repeat(PayboxDataBuilder.ESTABLISHMENT_NAME_MAX));
        assertThatThrownBy(() -> settings.validate(key, "n".repeat(PayboxDataBuilder.ESTABLISHMENT_NAME_MAX + 1))).isInstanceOf(DomainException.class);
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
        handler.reset();
        // PLAN, PACK y MEMBERSHIP ya tienen consumidor real: un propósito que nadie atiende (se resuelve antes de escribir nada, así que
        // el CHECK de payment_intent.purpose nunca llega a mirarse)
        handler.arm("PLAN", 1000);   // armado para otro propósito: tampoco reclama este

        assertFails(() -> service.create(cmd("DONATION", "X", payer(ID))), ErrorCode.VALIDATION);

        assertThat(intentCount()).isZero();
        assertThat(handler.quotes()).isEmpty();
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

    @Test
    void capsComeFromTheApplicationConfiguration() {
        assertThat(props.intentsPerHourCheckout()).isEqualTo(10);
        assertThat(props.intentsPerHourMembership()).isEqualTo(200);
    }

    @Test
    void checkoutIntentsAreCappedPerInstitutionPerHour() {
        // PLAN y PACK cuentan juntos: 10 en una hora y el 11.º es 429 con Retry-After, sin cotizar ni insertar nada
        for (int i = 0; i < 5; i++) service.create(cmd("PLAN", "BASIC:MONTHLY", payer(ID)));
        for (int i = 0; i < 5; i++) service.create(cmd("PACK", "AI_100", payer(ID)));
        assertThat(intentCount()).isEqualTo(10);

        DomainException planFails = rateLimited(() -> service.create(cmd()));
        DomainException packFails = rateLimited(() -> service.create(cmd("PACK", "AI_100", payer(ID))));

        for (DomainException e : new DomainException[] {planFails, packFails}) {
            assertThat(e).isNotNull();
            assertThat(e.code()).isEqualTo(ErrorCode.RATE_LIMITED);
            assertThat(e.code().status().value()).isEqualTo(429);
            assertThat(((Number) e.properties().get("retryAfterSeconds")).longValue()).isBetween(1L, 3600L);
        }
        assertThat(intentCount()).isEqualTo(10);
    }

    @Test
    void rateLimitedRequestNeverCallsQuote() {
        seed(t.tenantId(), "PLAN", 10, "5 minutes");

        assertFails(() -> service.create(cmd()), ErrorCode.RATE_LIMITED);

        // ni el consumidor del propósito ni la tabla de pedidos se tocan
        assertThat(handler.quotes()).isEmpty();
        assertThat(intentCount()).isEqualTo(10);
    }

    @Test
    void theCapIsCheckedAfterTheConfigurationAndIdentificationValidation() {
        seed(t.tenantId(), "PLAN", 10, "5 minutes");

        // con el tope agotado, una identificación inválida sigue siendo 422 y PagoPlux apagado sigue siendo 503
        assertFails(() -> service.create(cmd("PLAN", "BASIC:MONTHLY", payer("1710034066"))), ErrorCode.VALIDATION);
        PagoPluxTestSettings.clear(settings, rootId);
        assertFails(() -> service.create(cmd()), ErrorCode.PAGOPLUX_NOT_CONFIGURED);
    }

    @Test
    void membershipIntentsHaveTheirOwnHigherCap() {
        // el tope de PLAN/PACK agotado no frena la membresía
        seed(t.tenantId(), "PLAN", 10, "5 minutes");
        assertFails(() -> service.create(cmd()), ErrorCode.RATE_LIMITED);
        seed(t.tenantId(), "MEMBERSHIP", 199, "5 minutes");

        // la 200.ª de membresía pasa y la 201.ª es 429
        service.create(cmdFor(t.tenantId(), null, "MEMBERSHIP"));
        assertThat(rateLimited(() -> service.create(cmdFor(t.tenantId(), null, "MEMBERSHIP")))).isNotNull().satisfies(e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.RATE_LIMITED);
            assertThat(e.code().status().value()).isEqualTo(429);
        });
        assertThat(superuserCount("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "' AND purpose = 'MEMBERSHIP'")).isEqualTo(200);
    }

    @Test
    void membershipIntentsDoNotSpendTheCheckoutCap() {
        seed(t.tenantId(), "MEMBERSHIP", 200, "5 minutes");

        IntentCreated created = service.create(cmd());

        assertThat(intents.byId(created.intentId())).isPresent();
        assertFails(() -> service.create(cmdFor(t.tenantId(), null, "MEMBERSHIP")), ErrorCode.RATE_LIMITED);
    }

    @Test
    void oneReferenceCannotSpendTheWholeMembershipCapOfTheInstitution() {
        // un anónimo con un solo id de alta PENDING válido: el 6.º pedido de esa referencia en la hora es 429; otra referencia sigue pasando
        for (int i = 0; i < 5; i++) service.create(cmdFor(t.tenantId(), null, "MEMBERSHIP"));

        DomainException e = rateLimited(() -> service.create(cmdFor(t.tenantId(), null, "MEMBERSHIP")));

        assertThat(e).isNotNull();
        assertThat(e.code()).isEqualTo(ErrorCode.RATE_LIMITED);
        assertThat(e.code().status().value()).isEqualTo(429);
        assertThat(((Number) e.properties().get("retryAfterSeconds")).longValue()).isBetween(1L, 3600L);
        assertThat(handler.quotes()).hasSize(5);   // el refusado ni siquiera cotiza
        IntentCreated other = service.create(new CreateIntent(t.tenantId(), null, "MEMBERSHIP", "OTRA-ALTA", payer(ID)));
        assertThat(intents.byId(other.intentId()).orElseThrow().purposeRef()).isEqualTo("OTRA-ALTA");
        assertThat(superuserCount("SELECT count(*) FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "' AND purpose = 'MEMBERSHIP'")).isEqualTo(6);
    }

    /** Como el consumidor real de MEMBERSHIP: la referencia es un UUID y mal formada es 422 sin el valor. */
    private static String canonicalUuid(String ref) {
        try {
            return UUID.fromString(ref.strip()).toString();
        } catch (IllegalArgumentException e) {
            throw new DomainException(ErrorCode.VALIDATION, "ref");
        }
    }

    private static final String SUB = "0a1b2c3d-0000-4000-8000-00000000000a";

    @Test
    void spellingsOfOneReferenceShareThePerReferenceCap() {
        handler.canonicalizeWith(IntentServiceTest::canonicalUuid);
        // cinco grafías del mismo id: mayúsculas, minúsculas, grupos cortos, con espacios y mezcla; todas cuentan en el mismo cupo
        String[] spellings = {"0A1B2C3D-0000-4000-8000-00000000000A", SUB, "a1b2c3d-0-4000-8000-a", "  " + SUB + "  ", "0a1B2c3D-0-4000-8000-0A"};
        for (String s : spellings) service.create(new CreateIntent(t.tenantId(), null, "MEMBERSHIP", s, payer(ID)));

        // la 6.ª, con cualquier grafía (también una nueva), es 429 y ni cotiza ni deja fila
        DomainException e = rateLimited(() -> service.create(new CreateIntent(t.tenantId(), null, "MEMBERSHIP", "A1B2C3D-0-4000-8000-A", payer(ID))));
        assertThat(e).isNotNull();
        assertThat(e.code()).isEqualTo(ErrorCode.RATE_LIMITED);
        assertThat(e.code().status().value()).isEqualTo(429);
        assertThat(((Number) e.properties().get("retryAfterSeconds")).longValue()).isBetween(1L, 3600L);
        assertThat(handler.quotes()).hasSize(5);

        // se guarda y se cotiza la forma canónica (minúsculas, grupos completos), nunca la del cliente
        assertThat(handler.quotes()).extracting(QuoteRequest::ref).containsOnly(SUB);
        assertThat(jdbc.queryForList("SELECT DISTINCT purpose_ref FROM payment_intent WHERE tenant_id = ?", String.class, t.tenantId())).containsExactly(SUB);

        // el tope es por referencia, no de la institución: otra alta sigue pasando
        String other = "0b1b2c3d-0000-4000-8000-00000000000b";
        IntentCreated created = service.create(new CreateIntent(t.tenantId(), null, "MEMBERSHIP", other.toUpperCase(), payer(ID)));
        assertThat(intents.byId(created.intentId()).orElseThrow().purposeRef()).isEqualTo(other);
        assertThat(intentCount()).isEqualTo(6);
    }

    @Test
    void aReferenceThatCannotBeCanonicalizedFailsAsBeforeWithoutTouchingTheCaps() {
        handler.canonicalizeWith(IntentServiceTest::canonicalUuid);
        for (int i = 0; i < 4; i++) service.create(new CreateIntent(t.tenantId(), null, "MEMBERSHIP", SUB, payer(ID)));

        // basura: el mismo 422 que daba la cotización, sin cotizar, sin fila y sin gastar el cupo de nadie
        for (int i = 0; i < 10; i++) {
            assertFails(() -> service.create(new CreateIntent(t.tenantId(), null, "MEMBERSHIP", "no-es-un-uuid", payer(ID))), ErrorCode.VALIDATION);
        }
        assertThat(handler.quotes()).hasSize(4);
        assertThat(intentCount()).isEqualTo(4);
        // el 5.º de la referencia válida aún cabe
        service.create(new CreateIntent(t.tenantId(), null, "MEMBERSHIP", SUB, payer(ID)));
        assertThat(intentCount()).isEqualTo(5);
    }

    @Test
    void theDefaultCanonicalFormStripsSurroundingSpaces() {
        // sin canonicalización propia (la SPI por omisión): la referencia con espacios cuenta y se guarda sin ellos
        IntentCreated created = service.create(cmd("PACK", "  AI_100 \t", payer(ID)));

        assertThat(intents.byId(created.intentId()).orElseThrow().purposeRef()).isEqualTo("AI_100");
        assertThat(handler.quotes()).extracting(QuoteRequest::ref).containsExactly("AI_100");
    }

    @Test
    void capsComeWithThePerReferenceDefault() {
        assertThat(props.intentsPerHourPerRef()).isEqualTo(5);
    }

    @Test
    void capIsPerInstitution() {
        seed(t.tenantId(), "PLAN", 10, "5 minutes");
        assertFails(() -> service.create(cmd()), ErrorCode.RATE_LIMITED);
        var other = provision("otra");

        IntentCreated created = service.create(cmdFor(other.tenantId(), other.adminUserId(), "PLAN"));

        assertThat(intents.byId(created.intentId()).orElseThrow().tenantId()).isEqualTo(other.tenantId());
        assertThat(intentCount(other.tenantId())).isEqualTo(1);
    }

    /**
     * Un pedido ya existente de la institución, con su estado y su edad (p. ej. {@code '10 minutes'}); reclamado (con transacción y
     * {@code claimed_at}) si su estado es {@code CLAIMED} o {@code SETTLING}. Devuelve su id.
     */
    private UUID existing(UUID tenantId, String purpose, String ref, String status, String age) {
        UUID id = UUID.randomUUID();
        boolean claimed = status.equals("CLAIMED") || status.equals("SETTLING");
        superuser("""
                INSERT INTO payment_intent (id, tenant_id, purpose, purpose_ref, amount_cents, base0_cents, base12_cents, description, payer_id_hash, status,
                                            transaction_id, expires_at, claimed_at, created_at, updated_at)
                VALUES ('%s', '%s', '%s', '%s', 2500, 2500, 0, 'Existente', 'hash-existente', '%s', %s, now() + interval '2 hours', %s,
                        now() - interval '%s', now() - interval '%s')"""
                .formatted(id, tenantId, purpose, ref, status, claimed ? "'tx-" + id + "'" : "NULL", claimed ? "now() - interval '" + age + "'" : "NULL", age, age));
        return id;
    }

    private static void assertInProgress(Runnable action, UUID existingId) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.code()).isEqualTo(ErrorCode.PAYMENT_IN_PROGRESS);
            assertThat(e.code().status().value()).isEqualTo(409);
            // el pedido existente, para que la página lo reanude en lugar de cobrar otra vez; nada más
            assertThat(e.properties()).containsOnlyKeys("intentId").containsEntry("intentId", existingId.toString());
        });
    }

    @Test
    void aClaimedOrSettlingIntentOfTheSameCanonicalRefBlocksANewOneWith409AndItsId() {
        // un PLAN reclamado bloquea su misma referencia (con la forma canónica por omisión: sin espacios alrededor)
        UUID plan = existing(t.tenantId(), "PLAN", "BASIC:MONTHLY", "CLAIMED", "1 minute");
        assertInProgress(() -> service.create(cmd("PLAN", "  BASIC:MONTHLY ", payer(ID))), plan);

        handler.canonicalizeWith(IntentServiceTest::canonicalUuid);
        UUID claimed = existing(t.tenantId(), "MEMBERSHIP", SUB, "CLAIMED", "10 minutes");
        String other = "0b1b2c3d-0000-4000-8000-00000000000b";
        UUID settling = existing(t.tenantId(), "MEMBERSHIP", other, "SETTLING", "3 hours");

        // otra grafía de la misma referencia: la comprobación mira la forma canónica
        assertInProgress(() -> service.create(new CreateIntent(t.tenantId(), null, "MEMBERSHIP", "0A1B2C3D-0-4000-8000-A", payer(ID))), claimed);
        assertInProgress(() -> service.create(new CreateIntent(t.tenantId(), t.adminUserId(), "MEMBERSHIP", other.toUpperCase(), payer(ID))), settling);

        assertThat(handler.quotes()).isEmpty();
        assertThat(intentCount()).isEqualTo(3);
    }

    @Test
    void anOrderSentToReviewNoLongerBlocksTheSameReference() {
        // un CLAIMED de hace 30 minutos (atascado: pasa los 15 de la bandeja) y dentro de las 24 h bloquea su referencia con 409
        UUID blocker = existing(t.tenantId(), "PLAN", "BASIC:MONTHLY", "CLAIMED", "30 minutes");
        assertInProgress(() -> service.create(cmd()), blocker);

        // «Enviar a revisión» (ola 2, R6): el pedido sale de CLAIMED/SETTLING, así que deja de bloquear; sigue en revisión para una persona
        settlement.sendToReviewFromInbox(blocker, "El pagador cerró el Paybox sin pagar", UUID.randomUUID());

        IntentCreated created = service.create(cmd());

        assertThat(intents.byId(created.intentId()).orElseThrow().status()).isEqualTo("PENDING");
        assertThat(intents.byId(blocker).orElseThrow().status()).isEqualTo("REVIEW");
        assertThat(intents.inProgress(t.tenantId(), "PLAN", "BASIC:MONTHLY")).isEmpty();
        assertThat(intentCount()).isEqualTo(2);
    }

    @Test
    void aPendingIntentDoesNotBlock() {
        // un Paybox cerrado sin pagar debe poder reintentarse; tampoco bloquean el caducado, el de revisión ni el ya pagado
        for (String status : new String[] {"PENDING", "EXPIRED", "REVIEW", "PAID"}) existing(t.tenantId(), "PLAN", "BASIC:MONTHLY", status, "2 hours");

        IntentCreated created = service.create(cmd());

        assertThat(intents.byId(created.intentId()).orElseThrow().status()).isEqualTo("PENDING");
        assertThat(intentCount()).isEqualTo(5);
    }

    @Test
    void anIntentOlderThan24hDoesNotBlock() {
        UUID old = existing(t.tenantId(), "PLAN", "BASIC:MONTHLY", "CLAIMED", "25 hours");

        IntentCreated created = service.create(cmd());

        assertThat(intents.byId(created.intentId())).isPresent();
        // el antiguo no desaparece: sigue en la lista de atascados de la bandeja
        assertThat(intents.stuck(Instant.now().minus(Duration.ofHours(1)), Instant.now().minus(Duration.ofMinutes(10)), 1000))
                .extracting(Intent::id).contains(old);
        // y dentro de la ventana sí bloquea (23 h)
        UUID recent = existing(t.tenantId(), "PLAN", "BASIC:MONTHLY", "SETTLING", "23 hours");
        assertInProgress(() -> service.create(cmd()), recent);
    }

    @Test
    void anotherRefOrAnotherTenantDoesNotBlock() {
        var other = provision("otra");
        existing(t.tenantId(), "PLAN", "PRO:MONTHLY", "CLAIMED", "5 minutes");          // otra referencia
        existing(t.tenantId(), "PACK", "BASIC:MONTHLY", "SETTLING", "5 minutes");       // otro propósito con la misma cadena
        existing(other.tenantId(), "PLAN", "BASIC:MONTHLY", "CLAIMED", "5 minutes");    // otra institución

        IntentCreated created = service.create(cmd());

        assertThat(intents.byId(created.intentId()).orElseThrow().tenantId()).isEqualTo(t.tenantId());
        assertThat(handler.quotes()).hasSize(1);
    }

    @Test
    void theCheckRunsBeforeTheCapsAndSpendsNothing() {
        UUID blocker = existing(t.tenantId(), "PLAN", "BASIC:MONTHLY", "CLAIMED", "2 hours");

        // más intentos que el cupo de la referencia (5) y que el de la institución (10): todos 409, ninguno cotiza ni deja fila
        for (int i = 0; i < 12; i++) assertInProgress(() -> service.create(cmd()), blocker);
        assertThat(handler.quotes()).isEmpty();
        assertThat(intentCount()).isEqualTo(1);

        // va después de validar y de canonicalizar: una identificación inválida sigue siendo 422
        assertFails(() -> service.create(cmd("PLAN", "BASIC:MONTHLY", payer("1710034066"))), ErrorCode.VALIDATION);

        // con el tope de la institución agotado, el pedido en curso se sigue reportando (409, no 429)
        seed(t.tenantId(), "PLAN", 10, "5 minutes");
        assertInProgress(() -> service.create(cmd()), blocker);

        // el cupo de la referencia sigue intacto: liquidado el bloqueante (y sin el tope de la institución), los 5 de la hora caben
        superuser("UPDATE payment_intent SET status = 'PAID' WHERE id = '" + blocker + "'");
        superuser("DELETE FROM payment_intent WHERE tenant_id = '" + t.tenantId() + "' AND purpose_ref LIKE 'SEED-%'");
        for (int i = 0; i < 5; i++) service.create(cmd());
        assertFails(() -> service.create(cmd()), ErrorCode.RATE_LIMITED);
    }

    @Test
    void rowsOlderThanAnHourDoNotCount() {
        seed(t.tenantId(), "PLAN", 10, "61 minutes");

        IntentCreated created = service.create(cmd());

        assertThat(intents.byId(created.intentId())).isPresent();
        // y los de hace 59 minutos todavía cuentan: faltan unos 60 s para que el más antiguo salga de la ventana
        seed(t.tenantId(), "PLAN", 9, "59 minutes");
        DomainException e = rateLimited(() -> service.create(cmd()));
        assertThat(e).isNotNull();
        assertThat(e.code()).isEqualTo(ErrorCode.RATE_LIMITED);
        assertThat(((Number) e.properties().get("retryAfterSeconds")).longValue()).isBetween(1L, 120L);
    }
}
