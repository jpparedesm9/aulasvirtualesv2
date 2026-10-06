package cloud.aulasvirtuales.lms.auth;

import java.util.UUID;

public record AuthOutcome(UUID userId, String locale) { }
