package cloud.aulasvirtuales.lms.shared.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TenantContextTest {

    @AfterEach
    void clear() { TenantContext.clear(); }

    @Test
    void emptyByDefaultAndPlatformFallback() {
        assertThat(TenantContext.current()).isEmpty();
        assertThat(TenantContext.currentOrPlatform()).isEqualTo(TenantContext.PLATFORM);
    }

    @Test
    void runAsRestoresPreviousValue() {
        UUID outer = UUID.randomUUID();
        UUID inner = UUID.randomUUID();
        TenantContext.set(outer);
        UUID seen = TenantContext.runAs(inner, TenantContext::require);
        assertThat(seen).isEqualTo(inner);
        assertThat(TenantContext.require()).isEqualTo(outer);
    }

    @Test
    void runAsRestoresEvenOnException() {
        UUID outer = UUID.randomUUID();
        TenantContext.set(outer);
        try {
            TenantContext.runAs(UUID.randomUUID(), () -> { throw new IllegalStateException("boom"); });
        } catch (IllegalStateException expected) { }
        assertThat(TenantContext.require()).isEqualTo(outer);
    }
}
