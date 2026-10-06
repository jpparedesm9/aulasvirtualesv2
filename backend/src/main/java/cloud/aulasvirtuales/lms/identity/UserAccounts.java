package cloud.aulasvirtuales.lms.identity;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface UserAccounts {
    UserAccount create(NewUser newUser);
    Optional<UserAccount> findByLogin(String emailOrUsername);
    Optional<UserAccount> findById(UUID id);
    Page<UserAccount> list(Pageable pageable);
    UserAccount update(UUID id, String displayName, String locale, String timezone, UserAccount.UserStatusView status);
    boolean verifyPassword(UUID userId, String rawPassword);
    void changePassword(UUID userId, String rawPassword);
    void recordFailure(UUID userId);
    void recordSuccess(UUID userId);
}
