package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Class: RealtimeKitConfigTest
 * Which settings make RealtimeKit usable, and when the R2 inbox bucket counts as configured. A blank bucket name means "no inbox".
 */
class RealtimeKitConfigTest {

    private static final String ACCOUNT = "0123456789abcdef0123456789abcdef";
    private static final String APP = "11111111-2222-3333-4444-555555555555";

    @Test
    void configuredWithoutInbox() {
        RealtimeKitConfig c = new RealtimeKitConfig(ACCOUNT, APP, "token", "", "", "", "", "");

        assertThat(c.isConfigured()).isTrue();
        assertThat(c.hasInbox()).isFalse();
    }

    @Test
    void anInboxBucketWithoutBothKeysIsNotConfigured() {
        assertThat(new RealtimeKitConfig(ACCOUNT, APP, "token", "bandeja", "access", "", "", "").isConfigured()).isFalse();
        assertThat(new RealtimeKitConfig(ACCOUNT, APP, "token", "bandeja", "", "secret", "", "").isConfigured()).isFalse();
        assertThat(new RealtimeKitConfig(ACCOUNT, APP, "token", "bandeja", "access", "secret", "", "").isConfigured()).isTrue();
    }

    @Test
    void aBlankBucketIgnoresStoredKeys() {
        RealtimeKitConfig c = new RealtimeKitConfig(ACCOUNT, APP, "token", "  ", "access", "secret", "", "");

        assertThat(c.hasInbox()).isFalse();
        assertThat(c.isConfigured()).isTrue();
    }
}
