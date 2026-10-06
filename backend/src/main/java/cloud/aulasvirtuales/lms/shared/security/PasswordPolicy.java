package cloud.aulasvirtuales.lms.shared.security;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class PasswordPolicy {

    public record PolicyRules(int minLength, boolean requireDigit, boolean requireUpper, boolean requireSymbol) {
        public static final PolicyRules DEFAULT = new PolicyRules(8, true, false, false);
    }

    private final Messages messages;

    public static final int MAX_LENGTH = 128;

    public PasswordPolicy(Messages messages) {
        this.messages = messages;
    }

    public void validate(String raw, PolicyRules rules) {
        List<String> broken = new ArrayList<>();
        String pwd = raw == null ? "" : raw;
        if (pwd.length() < rules.minLength()) broken.add(messages.get("password.min-length", rules.minLength()));
        if (rules.requireDigit() && pwd.chars().noneMatch(Character::isDigit)) broken.add(messages.get("password.require-digit"));
        if (rules.requireUpper() && pwd.chars().noneMatch(Character::isUpperCase)) broken.add(messages.get("password.require-upper"));
        if (rules.requireSymbol() && pwd.chars().allMatch(Character::isLetterOrDigit)) broken.add(messages.get("password.require-symbol"));
        if (pwd.length() > MAX_LENGTH) broken.add(messages.get("password.max-length", MAX_LENGTH));
        if (!broken.isEmpty()) throw new DomainException(ErrorCode.PASSWORD_POLICY, String.join(", ", broken));
    }
}
