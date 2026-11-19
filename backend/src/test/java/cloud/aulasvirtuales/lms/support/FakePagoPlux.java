package cloud.aulasvirtuales.lms.support;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * El aviso («Hook para Pago») de PagoPlux simulado: no es un servidor, solo fabrica la credencial Basic y el cuerpo JSON como los del
 * manual (§3 del estudio de integración) y los envía a {@code POST /api/webhooks/pagoplux}. Las credenciales son las que configura
 * {@link PagoPluxTestSettings}.
 */
public final class FakePagoPlux {
    public static final String CLIENT_ID = PagoPluxTestSettings.WEBHOOK_CLIENT_ID;
    public static final String CLIENT_SECRET = PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET;
    /** Nombre del pagador del cuerpo de ejemplo: nada del módulo debe guardarlo. */
    public static final String CLIENT_NAME = "CRISTIAN BASTIDAS";
    public static final String URI = "/api/webhooks/pagoplux";

    private FakePagoPlux() { }

    /** Valor de la cabecera: {@code Basic base64(id:secreto)}. */
    public static String basic(String id, String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((id + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    /** Cuerpo del aviso de pago de tarjeta, con el importe como número JSON de dos decimales ({@code 7.00}). */
    public static String body(String transactionId, String state, double amount, String clientId, String fecha) {
        return """
                {"amount": %s, "cardInfo": "XXXX XXXX XXXX 0000", "cardIssuer": "VISA", "cardType": "credit", "clientID": "%s", "clientName": "%s",
                 "fecha": "%s", "id_transaccion": "%s", "state": "%s", "token": "088021-200826-000019", "tipoPago": "TARJETA"}"""
                .formatted(String.format(Locale.ROOT, "%.2f", amount), clientId, CLIENT_NAME, fecha, transactionId, state);
    }

    /** Envía el aviso con la cabecera de credencial indicada ({@code Authorization} o {@code Authentication}); sin nombre, sin credencial. */
    public static MvcTestResult send(MockMvcTester mvc, String authHeaderName, String authValue, String json) {
        return send(mvc, authHeaderName, authValue, json, null);
    }

    /** Como {@link #send(MockMvcTester, String, String, String)}, desde la IP {@code clientIp} ({@code X-Forwarded-For}; nula, la del socket). */
    public static MvcTestResult send(MockMvcTester mvc, String authHeaderName, String authValue, String json, String clientIp) {
        MockMvcTester.MockMvcRequestBuilder request = mvc.post().uri(URI).contentType(MediaType.APPLICATION_JSON).content(json);
        if (authHeaderName != null) request = request.header(authHeaderName, authValue);
        if (clientIp != null) request = request.header("X-Forwarded-For", clientIp);
        return request.exchange();
    }
}
