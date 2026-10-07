package cloud.aulasvirtuales.lms.settings;

import java.time.Instant;
import java.util.UUID;

public record AuditEntry(UUID id, Instant at, UUID actor, String actorEmail, String action, String key, String detail) { }
