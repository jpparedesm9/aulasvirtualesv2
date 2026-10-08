package cloud.aulasvirtuales.lms.media.internal;

/** Credenciales vigentes de Bunny (descifradas). toString() nunca incluye las claves: este objeto puede acabar en un log. */
public record BunnyConfig(String libraryId, String apiKey, String tokenKey, String readonlyKey, String cdnHost) {

    public BunnyConfig {
        libraryId = blankToEmpty(libraryId);
        apiKey = blankToEmpty(apiKey);
        tokenKey = blankToEmpty(tokenKey);
        readonlyKey = blankToEmpty(readonlyKey);
        cdnHost = blankToEmpty(cdnHost);
    }

    /** Biblioteca y clave API: basta para subir y consultar. */
    public boolean isConfigured() { return !libraryId.isEmpty() && !apiKey.isEmpty(); }

    public boolean canSignPlayback() { return isConfigured() && !tokenKey.isEmpty(); }

    public boolean canVerifyWebhooks() { return !readonlyKey.isEmpty(); }

    /** Origen del CDN para la CSP del Worker (MEDIA_CDN_ORIGINS), o "" si no hay host. */
    public String cdnOrigin() { return cdnHost.isEmpty() ? "" : "https://" + cdnHost; }

    /** Lo propuesto (no vacío) sobre lo vigente: para «Probar conexión» antes de guardar. */
    public BunnyConfig withProposed(String libraryId, String apiKey, String tokenKey, String readonlyKey, String cdnHost) {
        return new BunnyConfig(or(libraryId, this.libraryId), or(apiKey, this.apiKey), or(tokenKey, this.tokenKey),
                or(readonlyKey, this.readonlyKey), or(cdnHost, this.cdnHost));
    }

    @Override
    public String toString() {
        return "BunnyConfig[libraryId=" + libraryId + ", cdnHost=" + cdnHost + ", apiKey=" + (apiKey.isEmpty() ? "-" : "****") + "]";
    }

    private static String blankToEmpty(String s) { return s == null ? "" : s.trim(); }

    private static String or(String proposed, String current) { return proposed == null || proposed.isBlank() ? current : proposed.trim(); }
}
