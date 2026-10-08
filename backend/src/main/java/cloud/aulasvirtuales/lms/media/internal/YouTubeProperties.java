package cloud.aulasvirtuales.lms.media.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** oEmbed de YouTube: host fijo, límite de tiempo corto y desactivable (tests y E2E sin red externa). */
@ConfigurationProperties("app.media.youtube")
public record YouTubeProperties(@DefaultValue("true") boolean oembedEnabled,
                                @DefaultValue("https://www.youtube.com/oembed") String oembedUrl,
                                @DefaultValue("3s") Duration timeout) { }
