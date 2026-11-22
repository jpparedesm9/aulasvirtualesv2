package cloud.aulasvirtuales.lms.pagoplux.internal;

/**
 * Class: TransactionIds
 *
 * Normalización única del {@code id_transaccion} de PagoPlux, la misma para el reclamo del navegador y para el aviso del webhook: sin
 * espacios alrededor y de 1 a {@value #MAX} caracteres. Así una misma transacción se escribe igual por los dos caminos (el casado compara
 * el texto exacto) y un valor desmesurado nunca llega al índice único de {@code payment_intent} ni al de {@code pagoplux_event}.
 */
public final class TransactionIds {
    /** El mismo tope que valida el cuerpo del reclamo ({@code ClaimBody}). */
    public static final int MAX = 128;

    private TransactionIds() { }

    /**
     * Function: normalize
     *
     * El id sin espacios alrededor, o {@code null} si falta, queda vacío o pasa de {@value #MAX} caracteres.
     *
     * Parameters:
     *
     *    raw - {@code id_transaccion} tal como llegó.
     *
     * Returns:
     *
     *    El id normalizado, o {@code null} si no es utilizable.
     */
    public static String normalize(String raw) {
        if (raw == null) return null;
        String v = raw.strip();
        return v.isEmpty() || v.length() > MAX ? null : v;
    }
}
