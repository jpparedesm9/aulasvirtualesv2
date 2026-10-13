package cloud.aulasvirtuales.lms.auth.internal;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.auth.internal.domain.RefreshToken;
import cloud.aulasvirtuales.lms.auth.internal.repo.RefreshTokenRepository;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Reutilización de un refresh ya rotado, determinista: sin hilos ni relojes reales (la carrera de RefreshGraceTest depende del orden de los relojes). */
class TokenServiceReuseTest {

    final RefreshTokenRepository repo = mock(RefreshTokenRepository.class);
    final UUID family = UUID.randomUUID();
    final RefreshToken rotated = new RefreshToken(UUID.randomUUID(), "hash", family, Instant.now().plusSeconds(600), "ua", "ip");

    TokenService service(Duration grace) {
        AuthProperties props = new AuthProperties("iss", Duration.ofMinutes(15), Duration.ofDays(7), null, "k", "/reset", Duration.ofHours(1), grace, null);
        when(repo.findByTokenHash(any())).thenReturn(Optional.of(rotated));
        when(repo.claim(any(), any())).thenReturn(0);                       // perdió la carrera del claim
        return new TokenService(mock(JwtKeys.class), props, repo, mock(UserAccounts.class));
    }

    @Test
    void withoutGraceALoserWhoStartedBeforeTheWinnersTimestampStillRevokesTheFamily() {
        // El ganador selló la rotación DESPUÉS del `now` del perdedor (relojes de dos hilos): la diferencia sale negativa.
        when(repo.findRotatedAt(any())).thenReturn(Optional.of(Instant.now().plusSeconds(5)));
        TokenService s = service(Duration.ZERO);
        assertThatThrownBy(() -> s.refresh("raw", "ua", "ip")).isInstanceOfSatisfying(DomainException.class, e -> org.assertj.core.api.Assertions.assertThat(e.code()).isEqualTo(ErrorCode.TOKEN_INVALID));
        verify(repo).revokeFamily(eq(family), any());
    }

    @Test
    void withinTheGraceTheFamilyIsKept() {
        when(repo.findRotatedAt(any())).thenReturn(Optional.of(Instant.now().minusSeconds(2)));
        TokenService s = service(Duration.ofSeconds(30));
        assertThatThrownBy(() -> s.refresh("raw", "ua", "ip")).isInstanceOf(DomainException.class);
        verify(repo, never()).revokeFamily(any(), any());
    }

    @Test
    void aRotationTimestampAheadOfTheClockCountsAsJustNowSoItIsWithinAnyGrace() {
        when(repo.findRotatedAt(any())).thenReturn(Optional.of(Instant.now().plusSeconds(5)));
        TokenService s = service(Duration.ofSeconds(30));
        assertThatThrownBy(() -> s.refresh("raw", "ua", "ip")).isInstanceOf(DomainException.class);
        verify(repo, never()).revokeFamily(any(), any());
    }

    @Test
    void outsideTheGraceTheFamilyIsRevoked() {
        when(repo.findRotatedAt(any())).thenReturn(Optional.of(Instant.now().minusSeconds(120)));
        TokenService s = service(Duration.ofSeconds(30));
        assertThatThrownBy(() -> s.refresh("raw", "ua", "ip")).isInstanceOf(DomainException.class);
        verify(repo).revokeFamily(eq(family), any());
    }
}
