package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MaterialTitleTest {

    @Test
    void truncateCountsCodePointsAndNeverSplitsASurrogatePair() {
        String emoji = new String(Character.toChars(0x1F600));
        String s = "a".repeat(254) + emoji + "zzz";                 // el par suplente cruza el límite en UTF-16
        String t = MaterialService.truncate(s);
        assertThat(t.codePointCount(0, t.length())).isEqualTo(MaterialService.MAX_TITLE);
        assertThat(t).endsWith(emoji);
        assertThat(MaterialService.truncate("corto")).isEqualTo("corto");
    }

    @Test
    void titleFromFilenameDropsTheExtensionButNeverReturnsEmpty() {
        assertThat(MaterialService.titleFromFilename("guia.pdf")).isEqualTo("guia");
        assertThat(MaterialService.titleFromFilename("a.b.pdf")).isEqualTo("a.b");
        assertThat(MaterialService.titleFromFilename(".pdf")).isEqualTo(".pdf");
        // Mismo criterio que el frontend (lib/material/files.ts): guiones y guiones bajos pasan a espacios.
        assertThat(MaterialService.titleFromFilename("sin-extension")).isEqualTo("sin extension");
        assertThat(MaterialService.titleFromFilename("Clase_1-final.mp4")).isEqualTo("Clase 1 final");
        assertThat(MaterialService.titleFromFilename("Guía_de-estudio.v2.pdf")).isEqualTo("Guía de estudio.v2");
        assertThat(MaterialService.titleFromFilename("a".repeat(300) + ".mp4")).hasSize(MaterialService.MAX_TITLE);
    }
}
