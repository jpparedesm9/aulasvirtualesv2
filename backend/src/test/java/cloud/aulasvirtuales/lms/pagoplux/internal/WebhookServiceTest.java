package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.json.JsonMapper;

/**
 * La lógica del webhook sin Spring ni base de datos: lo que el integrado ({@code PagoPluxWebhookTest}) no puede observar, como que la
 * liquidación se pida una sola vez y solo para un aviso nuevo, o cómo responde cuando falla la pimienta o la liquidación.
 */
class WebhookServiceTest {

    private static final String ID = "cliente-webhook";
    private static final String SECRET = "clave:con:puntos";
    private static final String BODY = """
            {"amount": 7.00, "clientID": "171-003 4065", "clientName": "CRISTIAN BASTIDAS", "fecha": "2020-08-26 09:40:46",
             "id_transaccion": "6a574ae6-1", "state": "PAGADO", "token": "088021-200826-000019", "tipoPago": "TARJETA"}""";

    private final PagoPluxConfigProvider config = mock(PagoPluxConfigProvider.class);
    private final PagoPluxEventStore events = mock(PagoPluxEventStore.class);
    private final IdentificationHasher hasher = mock(IdentificationHasher.class);
    private final SettlementService settlement = mock(SettlementService.class);
    private final WebhookService service = new WebhookService(config, events, hasher, settlement, JsonMapper.builder().build());

    @BeforeEach
    void configured() {
        when(config.freshOrThrow()).thenReturn(config(ID, SECRET));
        when(hasher.hash("1710034065")).thenReturn("hash-1710034065");
        when(events.insertIfAbsent(any())).thenReturn(true);
    }

    private static PagoPluxConfig config(String id, String secret) { return new PagoPluxConfig(true, "sandbox", "a@b.test", "Aulas", id, secret, 400, 30, "BASE0"); }

    private static String basic(String id, String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((id + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    private int handle(String authorization, String body) {
        return service.handle(Map.of("authorization", authorization == null ? "" : authorization), body == null ? null : body.getBytes(StandardCharsets.UTF_8));
    }

    private int handle() { return handle(basic(ID, SECRET), BODY); }

    @Test
    void aNewNoticeIsStoredAndThenHandedToTheSettlement() {
        assertThat(handle()).isEqualTo(200);

        ArgumentCaptor<Event> stored = ArgumentCaptor.forClass(Event.class);
        InOrder order = inOrder(events, settlement);
        order.verify(events).insertIfAbsent(stored.capture());
        order.verify(settlement).onEvent(stored.getValue().id());
        Event e = stored.getValue();
        assertThat(e.transactionId()).isEqualTo("6a574ae6-1");
        assertThat(e.state()).isEqualTo("PAGADO");
        assertThat(e.amountCents()).isEqualTo(700);
        assertThat(e.clientIdHash()).isEqualTo("hash-1710034065");   // la identificación llega normalizada al HMAC
        assertThat(e.voucher()).isEqualTo("088021-200826-000019");
        assertThat(e.intentId()).isNull();
        assertThat(e.processedAt()).isNull();
    }

    @Test
    void aRepeatedNoticeAlreadyProcessedIsAnsweredWithoutSettlingAgain() {
        when(events.insertIfAbsent(any())).thenReturn(false);
        when(events.byTransaction("6a574ae6-1", "PAGADO")).thenReturn(Optional.of(stored(Instant.now())));

        assertThat(handle()).isEqualTo(200);

        verifyNoInteractions(settlement);
    }

    @Test
    void aRepeatedNoticeNeverProcessedIsHandedToTheSettlementAgain() {
        // como el webhook de PayPal: la primera entrega se guardó pero no llegó a cerrarse (caída, o la liquidación falló)
        Event first = stored(null);
        when(events.insertIfAbsent(any())).thenReturn(false);
        when(events.byTransaction("6a574ae6-1", "PAGADO")).thenReturn(Optional.of(first));

        assertThat(handle()).isEqualTo(200);

        verify(settlement).onEvent(first.id());   // el aviso guardado, no el recién recibido
    }

    @Test
    void aRepeatedNoticeWhoseSettlementFailsAnswers500() {
        Event first = stored(null);
        when(events.insertIfAbsent(any())).thenReturn(false);
        when(events.byTransaction("6a574ae6-1", "PAGADO")).thenReturn(Optional.of(first));
        doThrow(new IllegalStateException("falla")).when(settlement).onEvent(first.id());

        assertThat(handle()).isEqualTo(500);
    }

    private static Event stored(Instant processedAt) {
        return new Event(UUID.randomUUID(), "6a574ae6-1", "PAGADO", 700, "hash-1710034065", null, null, "TARJETA", "088021-200826-000019", null, Instant.now(),
                null, processedAt, null);
    }

    @Test
    void aFailingSettlementAnswers500SoPagoPluxRetries() {
        doThrow(new IllegalStateException("falla")).when(settlement).onEvent(any());

        assertThat(handle()).isEqualTo(500);

        verify(events).insertIfAbsent(any());   // el aviso queda guardado aunque la liquidación falle
    }

    @Test
    void aHasherWithoutPepperAnswers500AndStoresNothing() {
        when(hasher.hash(any())).thenThrow(new IllegalStateException("sin pimienta"));

        assertThat(handle()).isEqualTo(500);

        verify(events, never()).insertIfAbsent(any());
        verifyNoInteractions(settlement);
    }

    @Test
    void aNoticeWithoutIdentificationIsStoredWithoutHash() {
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"clientID\": \"171-003 4065\",", ""))).isEqualTo(200);

        ArgumentCaptor<Event> stored = ArgumentCaptor.forClass(Event.class);
        verify(events).insertIfAbsent(stored.capture());
        assertThat(stored.getValue().clientIdHash()).isNull();
        verifyNoInteractions(hasher);
    }

    @Test
    void theCredentialIsSplitAtTheFirstColonOnly() {
        assertThat(handle(basic(ID, SECRET), BODY)).isEqualTo(200);                  // el secreto lleva ':'
        assertThat(handle(basic(ID, "clave"), BODY)).isEqualTo(401);
        assertThat(handle(basic(ID, "con:puntos"), BODY)).isEqualTo(401);
        assertThat(handle(basic("otro", SECRET), BODY)).isEqualTo(401);
        // sin ':' no hay par id/secreto
        assertThat(handle("Basic " + Base64.getEncoder().encodeToString(ID.getBytes(StandardCharsets.UTF_8)), BODY)).isEqualTo(401);
    }

    @Test
    void unconfiguredCredentialsRejectEvenAnEmptySecret() {
        for (PagoPluxConfig c : new PagoPluxConfig[] {config(null, null), config("", ""), config(ID, ""), config(ID, "  "), config(ID, null), config("  ", SECRET)}) {
            when(config.freshOrThrow()).thenReturn(c);
            assertThat(handle(basic("", ""), BODY)).isEqualTo(401);
            assertThat(handle(basic(ID, ""), BODY)).isEqualTo(401);
            assertThat(handle(basic(ID, SECRET), BODY)).isEqualTo(401);
        }
        verifyNoInteractions(events);
    }

    @Test
    void unreadableSettingsAnswer500SoPagoPluxRetriesInsteadOf401() {
        // la base no responde: no es «sin configurar» (401, que PagoPlux no reintenta y gasta el cupo de rechazos de la IP) sino un fallo recuperable
        when(config.freshOrThrow()).thenThrow(new DataAccessResourceFailureException("conexión caída: jdbc:postgresql://host/db"));

        assertThat(handle()).isEqualTo(500);
        assertThat(handle(basic("", ""), BODY)).isEqualTo(500);   // ni siquiera se mira la credencial recibida
        assertThat(handle(null, BODY)).isEqualTo(500);

        verifyNoInteractions(events, hasher, settlement);
    }

    @Test
    void anySupportedHeaderMayCarryTheCredentialAndTheSchemeIsCaseInsensitive() {
        assertThat(service.handle(Map.of("authentication", basic(ID, SECRET)), BODY.getBytes(StandardCharsets.UTF_8))).isEqualTo(200);
        assertThat(service.handle(Map.of("authorization", basic(ID, SECRET).replace("Basic", "basic")), BODY.getBytes(StandardCharsets.UTF_8))).isEqualTo(200);
        // otra credencial en la otra cabecera (p. ej. un Bearer que añade un intermediario) no estorba a la válida
        assertThat(service.handle(Map.of("authorization", "Bearer x", "authentication", basic(ID, SECRET)), BODY.getBytes(StandardCharsets.UTF_8))).isEqualTo(200);
        assertThat(service.handle(Map.of(), BODY.getBytes(StandardCharsets.UTF_8))).isEqualTo(401);
        assertThat(service.handle(Map.of("authorization", "Basic"), BODY.getBytes(StandardCharsets.UTF_8))).isEqualTo(401);
        assertThat(service.handle(Map.of("authorization", "Basic "), BODY.getBytes(StandardCharsets.UTF_8))).isEqualTo(401);
    }

    @Test
    void anAbsentEmptyOrOversizedBodyIsRejected() {
        assertThat(service.handle(Map.of("authorization", basic(ID, SECRET)), null)).isEqualTo(401);
        assertThat(handle(basic(ID, SECRET), "")).isEqualTo(401);
        assertThat(service.handle(Map.of("authorization", basic(ID, SECRET)), new byte[WebhookService.MAX_BODY + 1])).isEqualTo(401);
        verifyNoInteractions(events);
    }

    @Test
    void theBodyIsRejectedWhenTheMinimumFieldsAreNotText() {
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "123"))).isEqualTo(401);
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"PAGADO\"", "\"\""))).isEqualTo(401);
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"PAGADO\"", "null"))).isEqualTo(401);
        verifyNoInteractions(events);
    }

    /** Los WARN del servicio mientras corre la acción. */
    private static List<String> warnings(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(WebhookService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().filter(e -> e.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void anAuthenticatedButUnacceptableBodyIsLoggedWithTheFieldNamesOnly() {
        int[] status = new int[1];
        List<String> logged = warnings(() -> status[0] = handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "123").replace("7.00", "\"siete\"")));

        assertThat(status[0]).isEqualTo(401);
        assertThat(logged).singleElement().satisfies(m -> assertThat(m).contains("id_transaccion").contains("amount").doesNotContain("state")
                // ningún valor del cuerpo: ni la identificación, ni el nombre, ni el comprobante
                .doesNotContain("171-003 4065").doesNotContain("1710034065").doesNotContain("CRISTIAN").doesNotContain("088021").doesNotContain("123"));
        assertThat(warnings(() -> handle(basic(ID, SECRET), "no es json"))).singleElement().satisfies(m -> assertThat(m).contains("JSON"));
        assertThat(warnings(() -> handle(basic(ID, SECRET), "[1]"))).hasSize(1);
        assertThat(warnings(() -> handle(basic(ID, SECRET), ""))).hasSize(1);
        verifyNoInteractions(events);
    }

    @Test
    void anUnauthenticatedRequestIsNotLoggedAsAnUnacceptableNotice() {
        // sin credencial no se sabe si es de PagoPlux: no se registra nada (un tercero no llena el log)
        assertThat(warnings(() -> assertThat(handle(basic(ID, "otra"), "no es json")).isEqualTo(401))).isEmpty();
    }

    @Test
    void theTransactionIdIsTrimmedLikeTheClaimAndAnOverlongOneIsRejected() {
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "\"  6a574ae6-1 \""))).isEqualTo(200);
        ArgumentCaptor<Event> stored = ArgumentCaptor.forClass(Event.class);
        verify(events).insertIfAbsent(stored.capture());
        assertThat(stored.getValue().transactionId()).isEqualTo("6a574ae6-1");

        String max = "t".repeat(TransactionIds.MAX);
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "\"" + max + "\""))).isEqualTo(200);
        List<String> logged = warnings(() -> assertThat(handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "\"" + max + "x\""))).isEqualTo(401));
        assertThat(logged).singleElement().satisfies(m -> assertThat(m).contains("id_transaccion").doesNotContain(max));
        verify(events, org.mockito.Mockito.times(2)).insertIfAbsent(any());   // el desmesurado nunca llega a la base
    }

    @Test
    void theSuccessStateIsStoredCanonicallyWhateverItsCaseOrSpaces() {
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"PAGADO\"", "\" pagado \""))).isEqualTo(200);
        ArgumentCaptor<Event> stored = ArgumentCaptor.forClass(Event.class);
        verify(events).insertIfAbsent(stored.capture());
        assertThat(stored.getValue().state()).isEqualTo("PAGADO");
    }
}
