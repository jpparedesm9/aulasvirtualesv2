package cloud.aulasvirtuales.lms.media.internal.documents;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Class: DocumentsProperties
 *
 * Times of the document conversions ({@code app.media.documents}). The credentials are encrypted platform settings, not here.
 *
 * Parameters:
 *
 *    uploadTimeout - Total deadline of the upload of one file to the signed URL.
 */
@ConfigurationProperties("app.media.documents")
public record DocumentsProperties(@DefaultValue("PT2M") Duration uploadTimeout) {
    public DocumentsProperties {
        if (uploadTimeout == null || uploadTimeout.isNegative() || uploadTimeout.isZero()) uploadTimeout = Duration.ofMinutes(2);
    }
}
