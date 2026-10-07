package cloud.aulasvirtuales.lms.storage;

/** Orígenes que el frontend necesita en su CSP: base pública de assets y origen de las subidas prefirmadas. */
public record StorageEndpoints(String publicBaseUrl, String uploadOrigin) { }
