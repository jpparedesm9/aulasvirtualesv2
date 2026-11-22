package cloud.aulasvirtuales.lms.notification;

/**
 * Interface: Notifications
 *
 * Punto de entrada para que otros módulos avisen a los usuarios. El tipo del aviso debe haberse registrado antes con
 * {@link NotificationTypes}.
 */
public interface Notifications {

    /**
     * Function: publish
     *
     * Publica el aviso dentro de la transacción del llamador (o en una propia si no la hay): las filas se revierten con él y los
     * correos inmediatos salen solo tras el commit. Quita al actor, los nulos, los duplicados y las cuentas no activas (las
     * SUSPENDED solo si el tipo lo declara con {@code deliverToSuspended}); inserta una fila por destinatario cuyo modo no sea
     * {@code NONE} y pide correo a los de modo {@code ALL} hasta el tope de correos por publicación.
     *
     * Parameters:
     *
     *    request - Tipo, destinatarios, parámetros y enlace del aviso.
     *
     * Throws:
     *
     *    IllegalArgumentException si el tipo no está registrado.
     */
    void publish(NotificationRequest request);
}
