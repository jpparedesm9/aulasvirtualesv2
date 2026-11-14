package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import java.util.List;
import org.junit.jupiter.api.Test;

class AssetTypePolicyTest {

    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    @Test
    void brandingKeepsItsOriginalList() {
        assertThat(AssetTypePolicy.allows(AssetPurpose.BRANDING, "image/png")).isTrue();
        assertThat(AssetTypePolicy.allows(AssetPurpose.BRANDING, "application/pdf")).isTrue();
        assertThat(AssetTypePolicy.allows(AssetPurpose.BRANDING, DOCX)).isFalse();
    }

    @Test
    void courseMaterialAcceptsDocumentsAudioAndImagesButNotVideoOrActiveContent() {
        for (String ok : List.of("application/pdf", DOCX, "application/vnd.ms-excel", "text/csv", "text/plain; charset=utf-8",
                "application/zip", "audio/mpeg", "image/svg+xml", "IMAGE/PNG")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_MATERIAL, ok)).as(ok).isTrue();
        }
        for (String no : List.of("video/mp4", "text/html", "application/javascript", "application/x-msdownload", "")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_MATERIAL, no)).as(no).isFalse();
        }
        assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_MATERIAL, null)).isFalse();
    }

    @Test
    void activeTypesAreNeverInline() {
        assertThat(AssetTypePolicy.isInlineSafe("application/pdf")).isTrue();
        assertThat(AssetTypePolicy.isInlineSafe("image/svg+xml")).isFalse();
        assertThat(AssetTypePolicy.isInlineSafe("text/html")).isFalse();
        assertThat(AssetTypePolicy.isInlineSafe(DOCX)).isFalse();
        assertThat(AssetTypePolicy.contentDisposition(true, "guía 1.pdf")).isEqualTo("inline; filename=\"gu_a_1.pdf\"");
        assertThat(AssetTypePolicy.contentDisposition(false, "x.svg")).isEqualTo("attachment; filename=\"x.svg\"");
    }

    @Test
    void courseVideoOnlyAcceptsMp4AndWebmAndPlaysInline() {
        for (String ok : List.of("video/mp4", "video/webm", "VIDEO/MP4")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_VIDEO, ok)).as(ok).isTrue();
        }
        for (String no : List.of("video/quicktime", "video/x-matroska", "application/pdf", "image/png", "")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_VIDEO, no)).as(no).isFalse();
        }
        assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_MATERIAL, "video/mp4")).isFalse();   // el material sigue sin vídeos
        assertThat(AssetTypePolicy.isInlineSafe("video/mp4")).isTrue();
        assertThat(AssetTypePolicy.isInlineSafe("video/webm")).isTrue();
    }

    @Test
    void assignmentSubmissionMirrorsCourseMaterialWithoutSvgOrVideo() {
        for (String ok : List.of("application/pdf", DOCX, "image/png", "text/plain", "application/zip", "audio/mpeg")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.ASSIGNMENT_SUBMISSION, ok)).as(ok).isTrue();
        }
        for (String no : List.of("image/svg+xml", "video/mp4", "video/webm", "text/html", "")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.ASSIGNMENT_SUBMISSION, no)).as(no).isFalse();
        }
        assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_MATERIAL, "image/svg+xml")).isTrue();   // el material no cambia
    }

    @Test
    void quizImageAcceptsOnlyRasterImages() {
        for (String ok : List.of("image/png", "image/jpeg", "image/webp", "image/gif", "image/avif")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.QUIZ_IMAGE, ok)).as(ok).isTrue();
        }
        for (String no : List.of("image/svg+xml", "application/pdf", "text/plain", "video/mp4", "")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.QUIZ_IMAGE, no)).as(no).isFalse();
        }
    }

    @Test
    void scormPackageAcceptsOnlyZipAndIsNeverInline() {
        for (String ok : List.of("application/zip", "application/x-zip-compressed", "APPLICATION/ZIP")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.SCORM_PACKAGE, ok)).as(ok).isTrue();
            assertThat(AssetTypePolicy.isInlineSafe(ok)).as(ok).isFalse();
        }
        for (String no : List.of("application/x-7z-compressed", "application/gzip", "application/pdf", "text/html", "image/png",
                "application/octet-stream", "")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.SCORM_PACKAGE, no)).as(no).isFalse();
        }
        assertThat(AssetTypePolicy.allows(AssetPurpose.SCORM_PACKAGE, null)).isFalse();
    }

    @Test
    void forumAttachmentAcceptsOnlySafeImagesPdfAndPlainText() {
        for (String ok : List.of("image/png", "image/jpeg", "image/webp", "image/gif", "application/pdf", "text/plain; charset=utf-8")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.FORUM_ATTACHMENT, ok)).as(ok).isTrue();
        }
        for (String no : List.of("video/mp4", "image/svg+xml", "text/html", "application/zip", DOCX, "audio/mpeg", "")) {
            assertThat(AssetTypePolicy.allows(AssetPurpose.FORUM_ATTACHMENT, no)).as(no).isFalse();
        }
        assertThat(AssetTypePolicy.allows(AssetPurpose.COURSE_MATERIAL, "image/png")).isTrue();   // los demás propósitos no cambian
    }
}
