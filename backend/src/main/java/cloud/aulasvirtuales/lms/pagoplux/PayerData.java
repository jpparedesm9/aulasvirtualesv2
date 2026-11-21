package cloud.aulasvirtuales.lms.pagoplux;

/** Datos de facturación del pagador tal como los valida {@link PayerRules}. Nunca se persisten desde este módulo, salvo el HMAC de la identificación. */
public record PayerData(String identification, String name, String phone, String address, String email) { }
