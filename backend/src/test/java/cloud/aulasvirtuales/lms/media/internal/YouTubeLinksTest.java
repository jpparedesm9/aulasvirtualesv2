package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class YouTubeLinksTest {

    static final String ID = "dQw4w9WgXcQ";

    @Test
    void acceptsTheOfficialHostsAndUrlShapes() {
        for (String url : List.of("https://www.youtube.com/watch?v=" + ID, "https://youtube.com/watch?v=" + ID + "&t=10s",
                "http://YOUTUBE.com/watch?feature=share&v=" + ID, "https://m.youtube.com/watch?v=" + ID, "https://youtu.be/" + ID,
                "https://youtu.be/" + ID + "?si=abc", "https://www.youtube.com/embed/" + ID, "https://www.youtube.com/shorts/" + ID,
                "https://www.youtube.com/live/" + ID + "?feature=x", "  https://www.youtube.com/v/" + ID + "  ")) {
            assertThat(YouTubeLinks.parse(url)).as(url).contains(new YouTubeLink(ID));
        }
    }

    @Test
    void rejectsOtherHostsSchemesCredentialsAndMalformedIds() {
        for (String url : List.of("https://vimeo.com/123", "https://www.youtube.com.evil.com/watch?v=" + ID, "https://evil.com/youtu.be/" + ID,
                "javascript:alert(1)", "ftp://youtube.com/watch?v=" + ID, "https://user@youtube.com/watch?v=" + ID,
                "https://youtube.com:8443/watch?v=" + ID, "https://www.youtube.com/watch?v=corto", "https://www.youtube.com/playlist?list=PL1",
                "https://youtu.be/", "no es un enlace", "")) {
            assertThat(YouTubeLinks.parse(url)).as(url).isEmpty();
        }
        assertThat(YouTubeLinks.parse(null)).isEqualTo(Optional.empty());
    }

    @Test
    void rejectsMoreHostileShapes() {
        for (String url : List.of("https://youtu.be/" + ID + "x", "https://youtu.be/" + ID.substring(1),
                "https://user:pw@youtu.be/" + ID, "https://youtu.be:443/" + ID, "https://youtu.be:80/" + ID,
                "//youtube.com/watch?v=" + ID, "https://notyoutube.com/watch?v=" + ID, "https://youtube.com@evil.com/watch?v=" + ID,
                "https://evil.com#@youtube.com/watch?v=" + ID, "https://music.youtube.com/watch?v=" + ID,
                "https://www.youtube.com/watch?v=" + ID + "%0A", "https://www.youtube.com/watch?v=a%20b%20c%20d%20e",
                "https://www.youtube.com/watch?x=" + ID, "https://www.youtube.com/embed/", "https://www.youtube.com/embedx/" + ID,
                "file:///etc/passwd", "data:text/html,<script>", "https://youtu.be/" + ID + "%0A",
                "https://www.youtube.com/watch?v=" + "a".repeat(2100))) {
            assertThat(YouTubeLinks.parse(url)).as(url).isEmpty();
        }
    }

    @Test
    void buildsPrivacyEnhancedEmbedsAndThumbnails() {
        YouTubeLink link = new YouTubeLink(ID);
        assertThat(link.embedUrl()).isEqualTo("https://www.youtube-nocookie.com/embed/" + ID);
        assertThat(link.thumbnailUrl()).isEqualTo("https://i.ytimg.com/vi/" + ID + "/hqdefault.jpg");
        assertThat(link.watchUrl()).isEqualTo("https://www.youtube.com/watch?v=" + ID);
    }
}
