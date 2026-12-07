package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.AddParticipant;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.CreateMeeting;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfig;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfigProvider;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraException;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Class: NexoraMeetingBackendTest
 *
 * Mapping of an AulasVirtuales event and person onto Nexora's create-meeting and add-participant calls (spec 2026-12-06 §4.3), and the
 * translation of Nexora's tenant errors into the meeting service codes.
 */
class NexoraMeetingBackendTest {
    static final String REF = "mtg_0123456789ABCDEFGHJKMNPQRS";
    final NexoraClient client = mock(NexoraClient.class);
    final NexoraConfigProvider provider = mock(NexoraConfigProvider.class);
    final NexoraConfig cfg = new NexoraConfig("nx_TestKey", "https://nexora.example", null);
    final NexoraMeetingBackend backend = new NexoraMeetingBackend(client, provider);
    final UUID eventId = UUID.randomUUID(), tenantId = UUID.randomUUID();
    final EventStore.Row event = new EventStore.Row(eventId, null, "Clase en vivo", "", Instant.parse("2026-11-03T15:00:00Z"), 60,
            "America/Guayaquil", "ONLINE", null, null, null, UUID.randomUUID(), null, null, 0, null, null, null, false, null, null,
            "NEXORA", null, null);

    @BeforeEach
    void config() {
        when(provider.require()).thenReturn(cfg);
        when(provider.requireConnected()).thenReturn(cfg);
    }

    @Test
    void notConnectedRefusesCreationAndServerUrl() {
        when(provider.requireConnected()).thenThrow(new DomainException(ErrorCode.MEETINGS_NOT_CONFIGURED));
        assertThatThrownBy(() -> backend.createMeeting(event, tenantId, Instant.now()))
                .isInstanceOfSatisfying(DomainException.class, d -> assertThat(d.code()).isEqualTo(ErrorCode.MEETINGS_NOT_CONFIGURED));
        assertThatThrownBy(backend::serverUrl)
                .isInstanceOfSatisfying(DomainException.class, d -> assertThat(d.code()).isEqualTo(ErrorCode.MEETINGS_NOT_CONFIGURED));
        verify(client, times(0)).createMeeting(any(), any());
    }

    @Test
    void longTitleIsClampedTo200() {
        when(client.createMeeting(eq(cfg), any())).thenReturn(REF);
        backend.createMeeting(event.withTitle("T".repeat(300)), tenantId, Instant.now());
        ArgumentCaptor<CreateMeeting> body = ArgumentCaptor.forClass(CreateMeeting.class);
        verify(client).createMeeting(eq(cfg), body.capture());
        assertThat(body.getValue().title()).isEqualTo("T".repeat(200));
    }

    @Test
    void displayNameIsClampedTo100AndNeverBlank() {
        when(client.addParticipant(eq(cfg), eq(REF), any())).thenReturn("tok");
        MeetingBackend.Handle h = new MeetingBackend.Handle(eventId, REF);
        backend.issueToken(h, event, UUID.randomUUID(), "N".repeat(150), false);
        backend.issueToken(h, event, UUID.randomUUID(), "   ", false);
        // an emoji (two UTF-16 units, as Nexora counts) is never split in half
        backend.issueToken(h, event, UUID.randomUUID(), "a".repeat(99) + "😀" + "b", false);
        ArgumentCaptor<AddParticipant> body = ArgumentCaptor.forClass(AddParticipant.class);
        verify(client, times(3)).addParticipant(eq(cfg), eq(REF), body.capture());
        assertThat(body.getAllValues().get(0).name()).isEqualTo("N".repeat(100));
        assertThat(body.getAllValues().get(1).name()).isEqualTo("Participante");
        assertThat(body.getAllValues().get(2).name()).isEqualTo("a".repeat(99));
    }

    @Test
    void metadataCarriesTenantAndEvent() {
        when(client.createMeeting(eq(cfg), any())).thenReturn(REF);
        MeetingBackend.Created created = backend.createMeeting(event, tenantId, Instant.parse("2026-11-03T15:05:00Z"));
        ArgumentCaptor<CreateMeeting> body = ArgumentCaptor.forClass(CreateMeeting.class);
        verify(client).createMeeting(eq(cfg), body.capture());
        assertThat(body.getValue().title()).isEqualTo("Clase en vivo");
        assertThat(body.getValue().metadata()).isEqualTo(tenantId + "/" + eventId);
        // our key is the event's own id; Nexora's id is the reference
        assertThat(created).isEqualTo(new MeetingBackend.Created(eventId, REF));
        assertThat(backend.provider()).isEqualTo("NEXORA");
        assertThat(backend.serverUrl()).isEqualTo("https://nexora.example");
    }

    @Test
    void externalIdIsUserId() {
        UUID userId = UUID.randomUUID();
        when(client.addParticipant(eq(cfg), eq(REF), any())).thenReturn("tok");
        assertThat(backend.issueToken(new MeetingBackend.Handle(eventId, REF), event, userId, "Ana", false)).isEqualTo("tok");
        assertThat(backend.issueToken(new MeetingBackend.Handle(eventId, REF), event, userId, "Ana", true)).isEqualTo("tok");
        ArgumentCaptor<AddParticipant> body = ArgumentCaptor.forClass(AddParticipant.class);
        verify(client, times(2)).addParticipant(eq(cfg), eq(REF), body.capture());
        AddParticipant participant = body.getAllValues().get(0), host = body.getAllValues().get(1);
        assertThat(participant.externalId()).isEqualTo(userId.toString());
        assertThat(participant.role()).isEqualTo("participant");
        assertThat(participant.name()).isEqualTo("Ana");
        assertThat(participant.expiresAt()).isEqualTo(event.meetingClosesAt()).isEqualTo(Instant.parse("2026-11-03T18:00:00Z"));
        assertThat(host.role()).isEqualTo("host");
    }

    @Test
    void recordingNotSupported() {
        assertThat(backend.supportsRecording()).isFalse();
    }

    @Test
    void tenantErrorsMapToServiceCodesAndTheRestToProviderError() {
        assertCode(new NexoraException(402, "TENANT_SUSPENDED"), ErrorCode.MEETING_SERVICE_SUSPENDED);
        assertCode(new NexoraException(402, "BUDGET_EXCEEDED"), ErrorCode.MEETING_SERVICE_BUDGET_EXCEEDED);
        assertCode(new NexoraException(403, "SERVICE_DISABLED"), ErrorCode.MEETING_SERVICE_DISABLED);
        assertCode(new NexoraException(403, "KEY_SERVICE_MISMATCH"), ErrorCode.MEETING_SERVICE_DISABLED);
        assertCode(new NexoraException(401, "INVALID_KEY"), ErrorCode.MEETING_PROVIDER_ERROR);
        assertCode(new NexoraException(429, "RATE_LIMITED"), ErrorCode.MEETING_PROVIDER_ERROR);
        assertCode(new NexoraException(0, "timeout"), ErrorCode.MEETING_PROVIDER_ERROR);
    }

    private void assertCode(NexoraException ex, ErrorCode expected) {
        when(client.createMeeting(eq(cfg), any())).thenThrow(ex);
        assertThatThrownBy(() -> backend.createMeeting(event, tenantId, Instant.now()))
                .isInstanceOfSatisfying(DomainException.class, d -> assertThat(d.code()).isEqualTo(expected));
    }
}
