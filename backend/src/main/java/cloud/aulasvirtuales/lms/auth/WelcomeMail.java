package cloud.aulasvirtuales.lms.auth;

import java.util.UUID;

/**
 * Interface: WelcomeMail
 *
 * Bienvenida de las cuentas creadas en bloque (carga masiva): el mismo correo que la del alta a mano, por el carril masivo.
 */
public interface WelcomeMail {
    /**
     * Function: sendBulk
     *
     * Genera para la cuenta {@code userId} de la institución del contexto un enlace «crear contraseña» nuevo, válido
     * {@code app.auth.welcome-link-ttl} (7 días), que invalida los anteriores; arma el correo de bienvenida en el idioma de la cuenta
     * y lo entrega al carril masivo ({@code EmailSender.sendBulk}).
     *
     * El enlace se guarda en una transacción propia que se confirma *antes* de entregar el correo: un enlace que se deshace
     * nunca sale por correo, aunque la transacción del llamador se deshaga después.
     *
     * Parameters:
     *
     *    userId - Cuenta creada en bloque.
     *
     * Returns:
     *
     *    {@code true} si el servicio de correo aceptó el correo; {@code false}, sin generar enlace ni enviar nada, si la cuenta no
     *    existe en la institución o no está activa.
     *
     * Throws:
     *
     *    RuntimeException la del servicio de correo si no lo acepta: sin configurar o sin destinatario, o {@code MailRejectedException}
     *    si el carril masivo no lo admite (lleno, cupo de la institución agotado o apagándose). El enlace generado queda guardado pero
     *    no ha salido.
     */
    boolean sendBulk(UUID userId);
}
