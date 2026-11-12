package cloud.aulasvirtuales.lms.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class PathTricksTest {

    @Test
    void plainPathsAreNotTricks() {
        for (String p : List.of("/api/public/certificates/K7P3-9QX2-M4TD", "/api/public/certificates/K7P3-9QX2-M4TD/pdf",
                "/api/public/site/home", "/", "/api/public/a.b/c..d/...")) {
            assertThat(PathTricks.isTrick(p)).as(p).isFalse();
        }
    }

    @Test
    void dotSegmentsParametersEncodingAndOddSlashesAreTricks() {
        for (String p : List.of("/api/public/certificates/x/../../theme", "/api/public/certificates/..", "/api/public/./certificates/x",
                "/api/public/certificates/.", "/api/public/certificates/x;a=b", "/api/public/certificates/%2e%2e/theme",
                "/api/public/certificates/a%20b", "/api/public/certificates/x\\..\\theme", "/api/public/certificates//x", "//api/public/site")) {
            assertThat(PathTricks.isTrick(p)).as(p).isTrue();
        }
    }
}
