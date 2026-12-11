package cloud.aulasvirtuales.lms.media.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Class: MediaProperties
 *
 * Timings of the periodic video tasks ({@code app.media.*}). The task delays ({@code poll-delay}, {@code deletion-delay} and their
 * initial delays) are read directly by {@code MediaScheduler}.
 *
 * Parameters:
 *
 *    pollMinAge - A pending video is not reread by polling until it has been this long without news.
 */
@ConfigurationProperties("app.media")
public record MediaProperties(@DefaultValue("3m") Duration pollMinAge) { }
