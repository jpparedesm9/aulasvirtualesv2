package cloud.aulasvirtuales.lms.withdrawal.internal;

/** Destino del pago ya validado y normalizado. Se guarda cifrado; {@link #toString()} nunca muestra los datos (logs, excepciones). */
public record Destination(WithdrawalMethod method, String paypalEmail, String holderName, String bankName, String country,
                          String accountType, String accountNumber, String documentId) {
    @Override
    public String toString() { return "Destination[" + method + ", redacted]"; }
}
