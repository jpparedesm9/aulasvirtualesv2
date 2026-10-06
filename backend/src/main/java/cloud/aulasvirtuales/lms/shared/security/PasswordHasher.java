package cloud.aulasvirtuales.lms.shared.security;

import java.util.Map;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class PasswordHasher {

    private final PasswordEncoder encoder;

    public PasswordHasher() {
        Argon2PasswordEncoder argon2 = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
        DelegatingPasswordEncoder delegating = new DelegatingPasswordEncoder("argon2",
                Map.of("argon2", argon2, "bcrypt", new BCryptPasswordEncoder()));
        delegating.setDefaultPasswordEncoderForMatches(argon2);
        this.encoder = delegating;
    }

    public String hash(String raw) { return encoder.encode(raw); }

    public boolean matches(String raw, String hash) { return hash != null && encoder.matches(raw, hash); }

    /** true si el hash no usa el algoritmo por defecto y conviene re-hashear tras un login correcto. */
    public boolean needsRehash(String hash) { return hash == null || !hash.startsWith("{argon2}"); }
}
