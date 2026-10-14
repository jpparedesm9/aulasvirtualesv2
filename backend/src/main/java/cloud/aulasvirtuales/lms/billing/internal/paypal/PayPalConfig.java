package cloud.aulasvirtuales.lms.billing.internal.paypal;

/** Credenciales y modo guardados en el portal. */
public record PayPalConfig(String mode, String clientId, String clientSecret, String webhookId, String productId) {
    public boolean configured() { return clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank(); }
    public boolean webhookConfigured() { return webhookId != null && !webhookId.isBlank(); }
    public boolean live() { return "live".equals(mode); }
}
