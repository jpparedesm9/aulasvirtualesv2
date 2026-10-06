package cloud.aulasvirtuales.lms.identity;

import java.util.UUID;

public record UserAccount(UUID id, UUID tenantId, String username, String email, String displayName,
                          UserStatusView status, String locale, String timezone, String authMethod, boolean locked) {
    public enum UserStatusView { PENDING, ACTIVE, SUSPENDED }
}
