package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.pagoplux.PagoPluxStatus;
import cloud.aulasvirtuales.lms.pagoplux.PayerData;
import cloud.aulasvirtuales.lms.pagoplux.PayerRules;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.Quote;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.QuoteRequest;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Class: IntentService
 *
 * Creación de pedidos de pago y consulta de su estado (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.2 y §4.4). El importe y
 * la descripción los fija el servidor con la cotización del consumidor del propósito ({@link PaymentPurposeHandler#quote}); del pagador solo se
 * guarda el HMAC de la identificación (nombre, teléfono, dirección y correo viajan en la respuesta y el navegador los pasa al Paybox). Sin
 * transacción propia: la cotización de cada consumidor y la escritura del pedido abren la suya.
 */
@Service
public class IntentService {
    private static final Logger log = LoggerFactory.getLogger(IntentService.class);

    /** Descripción de respaldo: la columna no admite vacío y el Paybox necesita una. */
    static final String FALLBACK_DESCRIPTION = "Aulas Virtuales";

    /**
     * Class: CreateIntent
     *
     * Orden de crear un pedido. {@code userId} es nulo en el alta pública de membresía (no hay sesión).
     */
    public record CreateIntent(UUID tenantId, UUID userId, String purpose, String ref, Payer payer) { }

    /**
     * Class: Payer
     *
     * Datos de facturación del pagador. Nunca se persisten, salvo el HMAC de la identificación.
     */
    public record Payer(String identification, String name, String phone, String address, String email) { }

    /**
     * Class: IntentCreated
     *
     * Respuesta de la creación. {@code data} es lo que el navegador pasa a {@code Data.init} del Paybox; {@code environment} es
     * {@code sandbox} o {@code prod}.
     */
    public record IntentCreated(UUID intentId, Map<String, Object> data, Scripts scripts, String environment) { }

    /**
     * Class: Scripts
     *
     * Las dos direcciones de script que el navegador debe cargar (jQuery y el Paybox del entorno).
     */
    public record Scripts(String jquery, String paybox) { }

    /**
     * Class: IntentView
     *
     * Lo que el navegador puede ver de un pedido: id, estado, propósito y nota.
     */
    public record IntentView(UUID id, String status, String purpose, String note) { }

    private final PagoPluxStatus status;
    private final PagoPluxConfigProvider config;
    private final PagoPluxProperties props;
    private final IdentificationHasher hasher;
    private final PaymentIntentStore intents;
    private final ObjectProvider<PaymentPurposeHandler> handlers;

    public IntentService(PagoPluxStatus status, PagoPluxConfigProvider config, PagoPluxProperties props, IdentificationHasher hasher,
                         PaymentIntentStore intents, ObjectProvider<PaymentPurposeHandler> handlers) {
        this.status = status;
        this.config = config;
        this.props = props;
        this.hasher = hasher;
        this.intents = intents;
        this.handlers = handlers;
    }

    /**
     * Function: create
     *
     * Canonicaliza la referencia con el consumidor del propósito ({@link PaymentPurposeHandler#canonicalRef}; mal formada, su 422 sin tocar
     * ningún tope), cotiza con él (409/404 de su validación se propagan tal cual) y guarda el pedido {@code PENDING} con la referencia
     * canónica. 503
     * {@code PAGOPLUX_NOT_CONFIGURED} si PagoPlux no está activo y completo; 422 si la identificación no es una cédula o un RUC de
     * persona natural válidos, si tras sanearlos el nombre, la dirección o el teléfono quedan vacíos, o si el correo se queda sin un lado
     * de la arroba o el saneado lo altera (quitó, colapsó o cortó algo) ({@code payer.name}, {@code payer.address}, {@code payer.phone},
     * {@code payer.email}: el Paybox los exige; el correo no se corrige en silencio, porque {@code o&brien@x.com} llegaría como
     * {@code obrien@x.com}, quizá otro buzón; el error no echa ningún valor; la propiedad {@code field} del problema nombra el campo, también
     * {@code payer.identification}) o nadie atiende el propósito; 409 {@code PAYMENT_IN_PROGRESS} con la propiedad {@code intentId} si ya hay un pedido
     * {@code CLAIMED} o {@code SETTLING} de la misma institución, propósito y referencia canónica creado en las últimas 24 h (va antes de
     * los topes: no gasta cupo ni deja fila; {@code PENDING} no bloquea); 429 {@code RATE_LIMITED} si la institución ya creó su tope de
     * pedidos en la última hora (el tope va antes de cotizar: un pedido frenado no llama al consumidor ni deja fila).
     *
     * Parameters:
     *
     *    cmd - Institución, usuario (nulo en el alta pública), propósito, referencia y datos del pagador.
     *
     * Returns:
     *
     *    El id del pedido y lo que el navegador necesita para abrir el Paybox.
     *
     * Throws:
     *
     *    DomainException - Los códigos de arriba. Un propósito que cotiza un importe no positivo lanza {@code IllegalStateException}.
     */
    public IntentCreated create(CreateIntent cmd) {
        if (!status.enabled()) throw new DomainException(ErrorCode.PAGOPLUX_NOT_CONFIGURED);
        PagoPluxConfig cfg = config.current();
        // la configuración pudo cambiar entre las dos lecturas: sin ella completa no hay correo ni nombre del establecimiento para el Paybox
        if (!cfg.ready()) throw new DomainException(ErrorCode.PAGOPLUX_NOT_CONFIGURED);
        // el Paybox exige los datos libres del pagador: se valida lo que quedará tras el saneado (el mismo que aplica el constructor de data),
        // no lo que llegó, y antes de contar tope o escribir nada
        PayerData valid = PayerRules.validated(new PayerData(cmd.payer().identification(), cmd.payer().name(), cmd.payer().phone(),
                cmd.payer().address(), cmd.payer().email()));
        String identification = valid.identification();
        Payer payer = new Payer(identification, valid.name(), valid.phone(), valid.address(), valid.email());

        PaymentPurposeHandler handler = handlerFor(cmd.purpose());
        // la forma canónica antes de nada: la clave del tope, lo que se cotiza y lo que se guarda son la misma cadena, así dos grafías del
        // mismo objeto (un UUID en mayúsculas o con grupos cortos) cuentan en el mismo cupo; la mal formada falla aquí, sin gastar cupo
        String ref = handler.canonicalRef(cmd.ref());
        // un pedido de esta misma referencia ya reclamado o liquidándose: se reanuda ese (la página consulta su estado) en lugar de abrir un
        // segundo cobro. Antes de los topes: reintentar desde una pestaña recargada no gasta cupo ni deja fila
        UUID inProgress = intents.inProgress(cmd.tenantId(), cmd.purpose(), ref).orElse(null);
        if (inProgress != null) {
            log.info("Pedido PagoPlux {} en curso para la misma referencia: institución {}, propósito {}", inProgress, cmd.tenantId(), cmd.purpose());
            throw new DomainException(ErrorCode.PAYMENT_IN_PROGRESS).withProperty("intentId", inProgress.toString());
        }
        // antes de cotizar: un pedido frenado ni llama al consumidor ni deja fila
        throttle(cmd.tenantId(), cmd.purpose(), ref);
        Quote quote = handler.quote(new QuoteRequest(cmd.tenantId(), cmd.userId(), cmd.purpose(), ref));
        if (quote.amountCents() <= 0) {
            throw new IllegalStateException("El propósito " + cmd.purpose() + " cotizó un importe no positivo: " + quote.amountCents());
        }
        String description = DescriptionSanitizer.clean(quote.description());
        if (description.isEmpty()) description = FALLBACK_DESCRIPTION;
        AmountSplitter.Split split = AmountSplitter.split(quote.amountCents(), cfg.taxMode());

        UUID id = UUID.randomUUID();
        intents.insert(new Intent(id, cmd.tenantId(), cmd.userId(), cmd.purpose(), ref, quote.amountCents(), split.base0Cents(), split.base12Cents(),
                description, hasher.hash(identification), "PENDING", null, null, Instant.now().plus(props.intentTtl()), null, null, null, null, null));
        log.info("Pedido PagoPlux {} creado: institución {}, propósito {}, {} centavos", id, cmd.tenantId(), cmd.purpose(), quote.amountCents());
        return new IntentCreated(id, PayboxDataBuilder.data(cfg, payer, identification, split, description), PayboxDataBuilder.scripts(cfg),
                PayboxDataBuilder.environment(cfg));
    }

    /**
     * Function: status
     *
     * El estado del pedido, solo dentro de su institución: el de otra se ve igual que uno inexistente (404).
     *
     * Parameters:
     *
     *    tenantId - Institución del solicitante.
     *    intentId - Pedido consultado.
     *
     * Returns:
     *
     *    La vista del pedido.
     *
     * Throws:
     *
     *    DomainException - 404 si no existe o es de otra institución.
     */
    public IntentView status(UUID tenantId, UUID intentId) {
        return intents.byId(intentId).filter(i -> i.tenantId().equals(tenantId)).map(i -> new IntentView(i.id(), i.status(), i.purpose(), i.note()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /**
     * Function: throttle
     *
     * Tope por {@code (propósito, referencia)} de la institución (5 por hora) y, después, por institución y hora, contando filas de la base
     * (vale entre réplicas), como el de checkouts de PayPal: 10 pedidos de
     * {@code PLAN}/{@code PACK} (juntos) y 200 de {@code MEMBERSHIP} (las altas públicas llegan en ráfagas legítimas), 429 al pasarse. Es un
     * freno y no un contador exacto: con peticiones simultáneas pueden colarse unas pocas.
     */
    private void throttle(UUID tenantId, String purpose, String ref) {
        // primero el de la referencia: con una sola referencia válida (p. ej. el id de un alta PENDING) un anónimo no agota el cupo de
        // membresías de toda la institución (las altas y renovaciones de los demás seguirían pasando)
        int perRef = props.intentsPerHourPerRef();
        List<Instant> sameRef = intents.createdLastHourForRef(tenantId, purpose, ref, perRef);
        if (sameRef.size() >= perRef) throw rateLimited(sameRef, tenantId, purpose, "por referencia");
        boolean membership = "MEMBERSHIP".equals(purpose);
        int limit = membership ? props.intentsPerHourMembership() : props.intentsPerHourCheckout();
        List<Instant> recent = intents.createdLastHour(tenantId, membership ? List.of("MEMBERSHIP") : List.of("PLAN", "PACK"), limit);
        if (recent.size() >= limit) throw rateLimited(recent, tenantId, purpose, "por institución");
    }

    /**
     * Function: rateLimited
     *
     * 429 con el {@code Retry-After}: el cupo vuelve cuando el pedido más antiguo de la ventana cumple su hora.
     */
    private static DomainException rateLimited(List<Instant> window, UUID tenantId, String purpose, String which) {
        long retry = Math.max(1, Duration.between(Instant.now(), window.get(0).plus(Duration.ofHours(1))).toSeconds());
        log.warn("Tope de pedidos PagoPlux por hora alcanzado ({}): institución {}, propósito {}", which, tenantId, purpose);
        return new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", retry);
    }

    /**
     * Function: handlerFor
     *
     * El primero por orden de Spring cuyo {@code supports} sea verdadero.
     */
    private PaymentPurposeHandler handlerFor(String purpose) {
        return handlers.orderedStream().filter(h -> h.supports(purpose)).findFirst().orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "purpose"));
    }
}
