package cloud.aulasvirtuales.lms.identity;

public record NewUser(String username, String email, String displayName, String rawPassword, String locale) { }
