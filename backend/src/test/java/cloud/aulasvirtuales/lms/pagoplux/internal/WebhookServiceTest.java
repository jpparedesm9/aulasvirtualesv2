package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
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
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Reason;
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
    void anAbsentEmptyOrOversizedBodyIsQuarantined() {
        // contrato nuevo (ola 1, R1): autenticado pero ilegible ⇒ cuarentena y 200 (antes 401, que no se guardaba y gastaba el cupo por IP)
        assertThat(service.handle(Map.of("authorization", basic(ID, SECRET)), null)).isEqualTo(200);
        assertThat(handle(basic(ID, SECRET), "")).isEqualTo(200);
        assertThat(service.handle(Map.of("authorization", basic(ID, SECRET)), new byte[WebhookService.MAX_BODY + 1])).isEqualTo(200);
        // null (el controlador dejó de leer al pasar el tope) y un cuerpo mayor: «más de MAX_BODY bytes»
        verify(events, org.mockito.Mockito.times(2)).quarantine(Reason.BODY_TOO_LARGE, List.of(), null, null, null, WebhookService.MAX_BODY + 1);
        verify(events).quarantine(Reason.EMPTY_BODY, List.of(), null, null, null, 0);
        verify(events, never()).insertIfAbsent(any());
        verifyNoInteractions(settlement, hasher);
    }

    @Test
    void theBodyIsQuarantinedWhenTheMinimumFieldsAreNotText() {
        // Ruling 6: un PAGADO ilegible da 500 (PagoPlux reintenta); el id numérico queda en la cuarentena como texto (B2), sin liquidar
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "123"))).isEqualTo(500);
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"PAGADO\"", "\"\""))).isEqualTo(200);
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"PAGADO\"", "null"))).isEqualTo(200);
        verify(events).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("id_transaccion")), eq("123"), eq("PAGADO"), eq(700), anyInt());
        verify(events, org.mockito.Mockito.times(2)).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("state")), eq("6a574ae6-1"), eq(null), eq(700), anyInt());
        verify(events, never()).insertIfAbsent(any());
        verifyNoInteractions(settlement);
    }

    @Test
    void anAuthenticatedUnreadableNoticeIsQuarantinedAndAnswered200Or500IfItIsAPaidNotice() {
        String notJson = "{no es json";
        String bigNumberState = BODY.replace("\"PAGADO\"", "42");
        String noTx = BODY.replace("\"id_transaccion\"", "\"otro\"");
        assertThat(handle(basic(ID, SECRET), notJson)).isEqualTo(200);
        assertThat(handle(basic(ID, SECRET), "[1, 2]")).isEqualTo(200);
        assertThat(handle(basic(ID, SECRET), "null")).isEqualTo(200);
        // Ruling 6: los que dicen PAGADO (sin id legible, importe negativo) dan 500 tras guardar la fila; el resto, 200
        assertThat(handle(basic(ID, SECRET), noTx)).isEqualTo(500);
        assertThat(handle(basic(ID, SECRET), bigNumberState)).isEqualTo(200);
        assertThat(handle(basic(ID, SECRET), BODY.replace("7.00", "-7.00"))).isEqualTo(500);

        verify(events).quarantine(Reason.NOT_JSON, List.of(), null, null, null, notJson.getBytes(StandardCharsets.UTF_8).length);
        verify(events).quarantine(Reason.NOT_AN_OBJECT, List.of(), null, null, null, 6);
        verify(events).quarantine(Reason.NOT_AN_OBJECT, List.of(), null, null, null, 4);
        verify(events).quarantine(Reason.INVALID_FIELDS, List.of("id_transaccion"), null, "PAGADO", 700, noTx.getBytes(StandardCharsets.UTF_8).length);
        // un estado numérico no es legible como texto: no se guarda su valor, solo que el campo falla
        verify(events).quarantine(Reason.INVALID_FIELDS, List.of("state"), "6a574ae6-1", null, 700, bigNumberState.getBytes(StandardCharsets.UTF_8).length);
        verify(events).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("amount")), eq("6a574ae6-1"), eq("PAGADO"), eq(null), anyInt());
        // ninguna ruta de cuarentena guarda el aviso, liquida, ni calcula el HMAC de la identificación
        verify(events, never()).insertIfAbsent(any());
        verifyNoInteractions(settlement, hasher);
    }

    @Test
    void aNoticeThatFailsAuthIsNeverQuarantined() {
        assertThat(handle(basic(ID, "otra"), "{no es json")).isEqualTo(401);
        assertThat(handle(basic(ID, "otra"), "")).isEqualTo(401);
        assertThat(handle(null, BODY.replace("\"PAGADO\"", "42"))).isEqualTo(401);
        assertThat(service.handle(Map.of(), null)).isEqualTo(401);
        verifyNoInteractions(events, settlement, hasher);
    }

    @Test
    void longStateAndTransactionIdAreCappedAndSanitizedInTheQuarantineAndTheLog() {
        // cada uno en su aviso: los dos juntos pasarían del tope del cuerpo (16 KiB)
        String longTx = "tx-<script>\\n".repeat(850);           // 10 200 caracteres con símbolos y un salto de línea escapado
        String longState = "PAGADO{}\\n" + "x".repeat(9990);
        int[] status = new int[2];

        List<String> logged = warnings(() -> {
            status[0] = handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "\"" + longTx + "\""));
            status[1] = handle(basic(ID, SECRET), BODY.replace("\"PAGADO\"", "\"" + longState + "\""));
        });

        // el id desmesurado viene con PAGADO: 500 tras guardar la fila (Ruling 6); el estado desmesurado no es PAGADO: 200
        assertThat(status).containsExactly(500, 200);
        ArgumentCaptor<String> tx = ArgumentCaptor.forClass(String.class);
        verify(events).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("id_transaccion")), tx.capture(), eq("PAGADO"), eq(700), anyInt());
        assertThat(tx.getValue()).hasSize(TransactionIds.MAX).matches("[A-Za-z0-9_ -]+").startsWith("tx-scripttx-script");
        ArgumentCaptor<String> state = ArgumentCaptor.forClass(String.class);
        verify(events).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("state")), eq("6a574ae6-1"), state.capture(), eq(700), anyInt());
        assertThat(state.getValue()).hasSize(32).matches("[A-Za-z0-9_ -]+").startsWith("PAGADOxx");
        assertThat(logged).hasSize(2).allSatisfy(m -> assertThat(m).hasSizeLessThan(400).doesNotContain("<script>").doesNotContain("xxxxxxxxxx").doesNotContain("\n"));
        // un valor desmesurado nunca llega al índice único de pagoplux_event
        verify(events, never()).insertIfAbsent(any());
        verifyNoInteractions(settlement);
    }

    @Test
    void aStateAtTheLimitIsStoredAndOneCharacterMoreIsQuarantined() {
        String max = "E".repeat(WebhookService.MAX_STATE);
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"PAGADO\"", "\" " + max + " \""))).isEqualTo(200);
        ArgumentCaptor<Event> stored = ArgumentCaptor.forClass(Event.class);
        verify(events).insertIfAbsent(stored.capture());
        assertThat(stored.getValue().state()).isEqualTo(max);

        assertThat(handle(basic(ID, SECRET), BODY.replace("\"PAGADO\"", "\"" + max + "E\""))).isEqualTo(200);
        verify(events).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("state")), eq("6a574ae6-1"), eq("E".repeat(32)), eq(700), anyInt());
        verify(events).insertIfAbsent(any());   // solo el primero
    }

    @Test
    void aQuarantineThatCannotBeStoredAnswers500SoPagoPluxRetries() {
        when(events.quarantine(any(), any(), any(), any(), any(), anyInt())).thenThrow(new DataAccessResourceFailureException("conexión caída"));

        assertThat(handle(basic(ID, SECRET), "{no es json")).isEqualTo(500);
        verifyNoInteractions(settlement);
    }

    @Test
    void theFailureLogSanitizesTheStateAndTheTransactionId() {
        doThrow(new IllegalStateException("falla")).when(settlement).onEvent(any());
        String body = BODY.replace("\"6a574ae6-1\"", "\"tx<1>\\nFALSO\"").replace("\"PAGADO\"", "\"ANULADO\\r\\nINYECTADO {}\"");
        int[] status = new int[1];

        List<String> logged = warnings(() -> status[0] = handle(basic(ID, SECRET), body));

        assertThat(status[0]).isEqualTo(500);
        assertThat(logged).singleElement().satisfies(m -> assertThat(m).doesNotContain("\n").doesNotContain("\r").doesNotContain("<").doesNotContain("{")
                .contains("tx1FALSO").contains("ANULADOINYECTADO"));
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

        assertThat(status[0]).isEqualTo(500);   // Ruling 6: un PAGADO ilegible se guarda en cuarentena y se responde 500 (R1 decía 200; antes 401)
        assertThat(logged).singleElement().satisfies(m -> assertThat(m).contains("id_transaccion").contains("amount").doesNotContain("state")
                // ningún valor del cuerpo: ni la identificación, ni el nombre, ni el comprobante
                .doesNotContain("171-003 4065").doesNotContain("1710034065").doesNotContain("CRISTIAN").doesNotContain("088021").doesNotContain("123"));
        assertThat(warnings(() -> handle(basic(ID, SECRET), "no es json"))).singleElement().satisfies(m -> assertThat(m).contains("JSON"));
        assertThat(warnings(() -> handle(basic(ID, SECRET), "[1]"))).hasSize(1);
        assertThat(warnings(() -> handle(basic(ID, SECRET), ""))).hasSize(1);
        verify(events, never()).insertIfAbsent(any());
        verifyNoInteractions(settlement);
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
        List<String> logged = warnings(() -> assertThat(handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "\"" + max + "x\""))).isEqualTo(500));   // Ruling 6 (PAGADO): antes 200, y antes de R1 401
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

    @Test
    void anUnreadablePaidNoticeIsQuarantinedAnd500SoPagoPluxRetries() {
        // Ruling 6: el aviso dice PAGADO (en cualquier forma) pero no se puede leer entero: fila de cuarentena y 500, sin liquidar
        String commaAmount = BODY.replace("7.00", "\"7,00\"");
        assertThat(handle(basic(ID, SECRET), commaAmount)).isEqualTo(500);
        assertThat(handle(basic(ID, SECRET), commaAmount)).isEqualTo(500);   // el reintento añade otra fila (no hay índice único: aceptado)
        assertThat(handle(basic(ID, SECRET), commaAmount.replace("\"PAGADO\"", "\"  pagado \""))).isEqualTo(500);
        verify(events, org.mockito.Mockito.times(3)).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("amount")), eq("6a574ae6-1"), eq("PAGADO"), eq(null), anyInt());
        // otro estado con el mismo importe ilegible: 200 (un reintento no lo arreglaría y no es dinero recibido)
        assertThat(handle(basic(ID, SECRET), commaAmount.replace("\"PAGADO\"", "\"ANULADO\""))).isEqualTo(200);
        verify(events).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("amount")), eq("6a574ae6-1"), eq("ANULADO"), eq(null), anyInt());
        verify(events, never()).insertIfAbsent(any());
        verifyNoInteractions(settlement, hasher);
    }

    @Test
    void anUnreadablePaidNoticeIsLoggedAs500WithoutValues() {
        List<String> logged = warnings(() -> assertThat(handle(basic(ID, SECRET), BODY.replace("7.00", "\"7,00\""))).isEqualTo(500));
        assertThat(logged).singleElement().satisfies(m -> assertThat(m).contains("amount").contains("PAGADO").contains("500")
                .doesNotContain("7,00").doesNotContain("6a574ae6").doesNotContain("CRISTIAN").doesNotContain("1710034065"));
    }

    @Test
    void aPaidQuarantineThatCannotBeStoredIsStill500() {
        when(events.quarantine(any(), any(), any(), any(), any(), anyInt())).thenThrow(new DataAccessResourceFailureException("conexión caída"));

        assertThat(handle(basic(ID, SECRET), BODY.replace("7.00", "\"7,00\""))).isEqualTo(500);
        assertThat(handle(basic(ID, SECRET), BODY.replace("7.00", "\"7,00\"").replace("\"PAGADO\"", "\"ANULADO\""))).isEqualTo(500);
        verifyNoInteractions(settlement);
    }

    @Test
    void aNumericTransactionIdIsKeptAsTextInTheQuarantineButNeverSettles() {
        // B2: el número llega a la fila de cuarentena como texto (saneado y con tope); la liquidación sigue sin aceptarlo
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "1234567890123"))).isEqualTo(500);
        verify(events).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("id_transaccion")), eq("1234567890123"), eq("PAGADO"), eq(700), anyInt());
        // un número desmesurado no se copia entero: queda cortado al tope de los ids
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "9".repeat(900)))).isEqualTo(500);
        verify(events).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("id_transaccion")), eq("9".repeat(TransactionIds.MAX)), eq("PAGADO"), eq(700), anyInt());
        // con decimales: su forma de texto, saneada (sin el punto)
        assertThat(handle(basic(ID, SECRET), BODY.replace("\"6a574ae6-1\"", "12.5").replace("\"PAGADO\"", "\"ANULADO\""))).isEqualTo(200);
        verify(events).quarantine(eq(Reason.INVALID_FIELDS), eq(List.of("id_transaccion")), eq("125"), eq("ANULADO"), eq(700), anyInt());
        verify(events, never()).insertIfAbsent(any());
        verifyNoInteractions(settlement);
    }
}
