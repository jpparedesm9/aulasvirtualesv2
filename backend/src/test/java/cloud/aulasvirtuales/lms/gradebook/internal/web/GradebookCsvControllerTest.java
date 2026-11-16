package cloud.aulasvirtuales.lms.gradebook.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.gradebook.internal.GradebookCsv;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * El cuerpo de la importación sin {@code Content-Length} (subida troceada, {@code Transfer-Encoding: chunked}): no se rechaza por
 * cabecera, se leen como mucho {@code MAX_BYTES + 1} bytes (nunca el cuerpo entero) y el servicio decide con ellos.
 */
class GradebookCsvControllerTest {

    /** Una petición troceada: sin longitud declarada. */
    static MockHttpServletRequest chunked(byte[] body) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/import") {
            @Override public int getContentLength() { return -1; }
            @Override public long getContentLengthLong() { return -1; }
        };
        r.setContent(body);
        r.addHeader("Transfer-Encoding", "chunked");
        return r;
    }

    @Test
    void aChunkedBodyIsReadUpToOneByteOverTheCapAndPassedOn() {
        GradebookCsv csv = mock(GradebookCsv.class);
        AtomicReference<byte[]> seen = new AtomicReference<>();
        when(csv.preview(any(), any())).thenAnswer(inv -> { seen.set(inv.getArgument(1)); return null; });
        UUID course = UUID.randomUUID();
        byte[] huge = new byte[GradebookCsv.MAX_BYTES + 4096];
        Arrays.fill(huge, (byte) 'x');

        new GradebookCsvController(csv).preview(course, chunked(huge));

        verify(csv).preview(eq(course), any());
        assertThat(seen.get()).hasSize(GradebookCsv.MAX_BYTES + 1);
    }

    @Test
    void aSmallChunkedBodyArrivesWhole() {
        GradebookCsv csv = mock(GradebookCsv.class);
        AtomicReference<byte[]> seen = new AtomicReference<>();
        when(csv.apply(any(), any())).thenAnswer(inv -> { seen.set(inv.getArgument(1)); return null; });
        byte[] body = "usuario;Lección\r\nalumna;8\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        new GradebookCsvController(csv).apply(UUID.randomUUID(), chunked(body));

        assertThat(seen.get()).isEqualTo(body);
    }

    @Test
    void aDeclaredLengthOverTheCapIsRejectedWithoutReading() {
        GradebookCsv csv = mock(GradebookCsv.class);
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/import") {
            @Override public long getContentLengthLong() { return GradebookCsv.MAX_BYTES + 1L; }
        };
        r.setContent(new byte[0]);

        assertThatThrownBy(() -> new GradebookCsvController(csv).apply(UUID.randomUUID(), r)).isInstanceOf(DomainException.class);
        verify(csv, never()).apply(any(), any());
    }
}
