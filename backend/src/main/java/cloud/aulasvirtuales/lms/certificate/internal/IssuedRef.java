package cloud.aulasvirtuales.lms.certificate.internal;

import java.time.Instant;
import java.util.UUID;

/** Un certificado emitido, para quien lo acaba de emitir o regenerar. {@code status}: {@code VALID} o {@code REVOKED}. */
public record IssuedRef(UUID id, String code, String status, Instant issuedAt) { }
