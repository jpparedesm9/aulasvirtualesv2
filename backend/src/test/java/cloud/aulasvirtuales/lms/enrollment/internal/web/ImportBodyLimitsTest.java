package cloud.aulasvirtuales.lms.enrollment.internal.web;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import jakarta.servlet.ServletInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;

/** Topes del cuerpo de la importación de matrículas: CSV por caracteres ({@code readCsv}) y JSON por bytes (advice). */
class ImportBodyLimitsTest {

    /** Flujo sin fin de «a» que cuenta los bytes que le piden. */
    private static final class Endless extends InputStream {
        final AtomicLong read = new AtomicLong();

        @Override
        public int read() {
            read.incrementAndGet();
            return 'a';
        }

        @Override
        public int read(byte[] b, int off, int len) {
            java.util.Arrays.fill(b, off, off + len, (byte) 'a');
            read.addAndGet(len);
            return len;
        }
    }

    private static MockHttpServletRequest csvRequest(String contentType, InputStream body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/tenant/courses/x/enrollments/import") {
            @Override public ServletInputStream getInputStream() { return new DelegatingServletInputStream(body); }
        };
        request.setContentType(contentType);
        return request;
    }

    private static MockHttpServletRequest csvRequest(String contentType, byte[] body) {
        return csvRequest(contentType, new ByteArrayInputStream(body));
    }

    private static void assertValidation(Throwable t) {
        assertThat(t).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
    }

    // ---- CSV

    @Test
    void csvExactlyAtTheLimitIsAcceptedAndOneCharOverIsRejected() {
        String atLimit = "a".repeat(EnrollmentController.MAX_CSV_CHARS);

        assertThat(EnrollmentController.readCsv(csvRequest("text/csv", atLimit.getBytes(UTF_8)))).isEqualTo(atLimit);
        assertThatThrownBy(() -> EnrollmentController.readCsv(csvRequest("text/csv", (atLimit + "a").getBytes(UTF_8))))
                .satisfies(ImportBodyLimitsTest::assertValidation);
    }

    @Test
    void csvLimitCountsCharactersNotBytes() {
        String accented = "ñ".repeat(EnrollmentController.MAX_CSV_CHARS); // 4 MB en UTF-8

        assertThat(EnrollmentController.readCsv(csvRequest("text/csv", accented.getBytes(UTF_8)))).hasSize(EnrollmentController.MAX_CSV_CHARS);
        assertThatThrownBy(() -> EnrollmentController.readCsv(csvRequest("text/csv", (accented + "ñ").getBytes(UTF_8))))
                .satisfies(ImportBodyLimitsTest::assertValidation);
    }

    @Test
    void anEndlessCsvStopsBeingReadNearTheLimit() {
        Endless body = new Endless();

        assertThatThrownBy(() -> EnrollmentController.readCsv(csvRequest("text/csv", body))).satisfies(ImportBodyLimitsTest::assertValidation);

        assertThat(body.read.get()).isBetween((long) EnrollmentController.MAX_CSV_CHARS, EnrollmentController.MAX_CSV_CHARS + 64_000L);
    }

    @Test
    void anEmptyCsvBodyIsNotReadable() {
        assertThatThrownBy(() -> EnrollmentController.readCsv(csvRequest("text/csv", new byte[0])))
                .isInstanceOf(HttpMessageNotReadableException.class);
    }

    @Test
    void csvIsDecodedWithTheRequestCharsetAndUtf8ByDefault() {
        String csv = "login\nmuñoz\n";

        assertThat(EnrollmentController.readCsv(csvRequest("text/csv", csv.getBytes(UTF_8)))).isEqualTo(csv);
        assertThat(EnrollmentController.readCsv(csvRequest("text/plain;charset=ISO-8859-1", csv.getBytes(ISO_8859_1)))).isEqualTo(csv);
        assertThat(EnrollmentController.readCsv(csvRequest("text/csv;charset=UTF-16", csv.getBytes(java.nio.charset.StandardCharsets.UTF_16))))
                .isEqualTo(csv);
        // sin charset en el Content-Type vale la codificación fijada en la petición, como hacía Spring
        MockHttpServletRequest latin = csvRequest("text/csv", csv.getBytes(ISO_8859_1));
        latin.setCharacterEncoding("ISO-8859-1");
        assertThat(EnrollmentController.readCsv(latin)).isEqualTo(csv);
    }

    @Test
    void anIoFailureWhileReadingTheCsvIsNotReadable() {
        InputStream broken = new InputStream() {
            @Override public int read() throws IOException { throw new IOException("conexión cortada"); }
        };

        assertThatThrownBy(() -> EnrollmentController.readCsv(csvRequest("text/csv", broken)))
                .isInstanceOf(HttpMessageNotReadableException.class).hasCauseInstanceOf(IOException.class);
    }

    // ---- JSON

    private final ImportBodyLimitAdvice advice = new ImportBodyLimitAdvice();

    private static HttpInputMessage message(InputStream body, long contentLength) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (contentLength >= 0) headers.setContentLength(contentLength);
        return new HttpInputMessage() {
            @Override public InputStream getBody() { return body; }
            @Override public HttpHeaders getHeaders() { return headers; }
        };
    }

    private HttpInputMessage limited(HttpInputMessage in) throws IOException {
        return advice.beforeBodyRead(in, null, EnrollmentController.ImportBody.class, null);
    }

    @Test
    void theJsonLimitAppliesOnlyToTheImportBody() {
        assertThat(advice.supports(null, EnrollmentController.ImportBody.class, null)).isTrue();
        assertThat(advice.supports(null, EnrollmentController.EnrolBody.class, null)).isFalse();
        assertThat(advice.supports(null, EnrollmentController.MethodBody.class, null)).isFalse();
    }

    @Test
    void jsonUpToTheLimitPassesThroughUntouched() throws IOException {
        byte[] small = "{\"rows\":[{\"login\":\"ana\"}]}".getBytes(UTF_8);
        byte[] atLimit = new byte[ImportBodyLimitAdvice.MAX_BYTES];
        java.util.Arrays.fill(atLimit, (byte) ' ');

        HttpInputMessage in = message(new ByteArrayInputStream(small), small.length);
        HttpInputMessage out = limited(in);
        assertThat(out.getBody().readAllBytes()).isEqualTo(small);
        assertThat(out.getHeaders()).isSameAs(in.getHeaders());
        assertThat(limited(message(new ByteArrayInputStream(atLimit), -1)).getBody().readAllBytes()).isEqualTo(atLimit);
    }

    @Test
    void jsonOneByteOverTheLimitIsRejected() {
        byte[] over = new byte[ImportBodyLimitAdvice.MAX_BYTES + 1];

        assertThatThrownBy(() -> limited(message(new ByteArrayInputStream(over), -1))).satisfies(ImportBodyLimitsTest::assertValidation);
    }

    @Test
    void aDeclaredLengthOverTheLimitIsRejectedWithoutReadingTheBody() {
        Endless body = new Endless();

        assertThatThrownBy(() -> limited(message(body, ImportBodyLimitAdvice.MAX_BYTES + 1L))).satisfies(ImportBodyLimitsTest::assertValidation);

        assertThat(body.read.get()).isZero();
    }

    @Test
    void anEndlessJsonBodyIsReadOnlyUpToOneByteOverTheLimit() {
        Endless body = new Endless();

        assertThatThrownBy(() -> limited(message(body, -1))).satisfies(ImportBodyLimitsTest::assertValidation);
        assertThat(body.read.get()).isEqualTo(ImportBodyLimitAdvice.MAX_BYTES + 1L);

        Endless lying = new Endless(); // Content-Length pequeño y cuerpo sin fin
        assertThatThrownBy(() -> limited(message(lying, 10))).satisfies(ImportBodyLimitsTest::assertValidation);
        assertThat(lying.read.get()).isEqualTo(ImportBodyLimitAdvice.MAX_BYTES + 1L);
    }
}
