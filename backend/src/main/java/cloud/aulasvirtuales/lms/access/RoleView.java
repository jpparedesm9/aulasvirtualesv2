package cloud.aulasvirtuales.lms.access;

import java.util.UUID;

public record RoleView(UUID id, String code, String name, String archetype) { }
