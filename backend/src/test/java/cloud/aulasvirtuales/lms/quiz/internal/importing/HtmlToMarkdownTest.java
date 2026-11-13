package cloud.aulasvirtuales.lms.quiz.internal.importing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** HTML de Moodle al Markdown restringido de la plataforma: lo que se convierte, lo que queda como texto y lo que se descarta. */
class HtmlToMarkdownTest {

    @Test
    void paragraphsBreaksBoldAndItalic() {
        var r = HtmlToMarkdown.convert("<p>Hola <strong>mundo</strong> y <em>tú</em>, <b>uno</b> <i>dos</i></p><p>Otra<br>línea</p>");
        assertThat(r.markdown()).isEqualTo("Hola **mundo** y *tú*, **uno** *dos*\n\nOtra\nlínea");
        assertThat(r.simplified()).isFalse();
        assertThat(r.images()).isEmpty();
    }

    @Test
    void listsBecomeDashLists() {
        var r = HtmlToMarkdown.convert("<p>Antes</p><ul><li>uno</li><li><strong>dos</strong></li></ul><ol><li>tres</li></ol>");
        assertThat(r.markdown()).isEqualTo("Antes\n\n- uno\n- **dos**\n\n- tres");
        assertThat(r.simplified()).isFalse();
    }

    @Test
    void httpsLinksAreKept() {
        var r = HtmlToMarkdown.convert("<p>Lee <a href=\"https://ejemplo.com/a b\">el sitio</a> o <a href='HTTPS://x.org/(1)'>este</a>.</p>");
        assertThat(r.markdown()).isEqualTo("Lee [el sitio](https://ejemplo.com/a%20b) o [este](HTTPS://x.org/%281%29).");
        assertThat(r.simplified()).isFalse();
    }

    @Test
    void linksTheFrontendWouldRefuseKeepOnlyTheirText() {
        // la regla de safeMarkdownHref (safe-url.ts): https o ruta interna, sin «&» ni barra invertida; aquí además absoluta
        for (String href : new String[]{"http://x.org", "https://x.org/?a=1&amp;b=2", "https://x.org/a\\b", "/curso/1",
                "https://user@x.org", "https://x.org:99999", "ftp://x.org"}) {
            var r = HtmlToMarkdown.convert("<p><a href=\"" + href + "\">sitio</a></p>");
            assertThat(r.markdown()).as(href).isEqualTo("sitio");
            assertThat(r.simplified()).as(href).isTrue();
        }
    }

    @Test
    void bracketsInTheLinkTextAreEscaped() {
        var r = HtmlToMarkdown.convert("<a href=\"https://x.org\">ver [nota] ]</a>");
        assertThat(r.markdown()).isEqualTo("[ver \\[nota\\] \\]](https://x.org)");
    }

    @Test
    void aJavascriptLinkIsDropped() {
        var r = HtmlToMarkdown.convert("<p>Haz <a href=\"javascript:alert(1)\">clic aquí</a> ya</p>");
        assertThat(r.markdown()).isEqualTo("Haz clic aquí ya");
        assertThat(r.markdown()).doesNotContain("javascript").doesNotContain("](");
        assertThat(r.simplified()).isTrue();
    }

    @Test
    void aTableBecomesTextAndIsMarkedSimplified() {
        var r = HtmlToMarkdown.convert("<p>Datos:</p><table><tr><th>País</th><th>Capital</th></tr><tr><td>Ecuador</td><td>Quito</td></tr></table>");
        assertThat(r.markdown()).doesNotContain("<").contains("Datos:");
        assertThat(r.markdown()).containsSubsequence("País", "Capital", "Ecuador", "Quito");
        assertThat(r.markdown()).contains("Ecuador Quito");
        assertThat(r.simplified()).isTrue();
    }

    @Test
    void entitiesAreDecoded() {
        var r = HtmlToMarkdown.convert("<p>&Ntilde;and&uacute;&nbsp;y &#241;&#xF1; &amp; &lt;b&gt; &laquo;x&raquo; &euro;</p>");
        assertThat(r.markdown()).isEqualTo("Ñandú y ññ & <b> «x» €");
        assertThat(r.simplified()).isFalse();
    }

    @Test
    void pluginfileImagesAreCollectedAndOthersDropped() {
        var r = HtmlToMarkdown.convert("<p>Mira <img src=\"@@PLUGINFILE@@/a%20b.png\" alt=\"x\"></p><p><img src=\"@@PLUGINFILE@@/c.jpg\"/></p>");
        assertThat(r.markdown()).isEqualTo("Mira");
        assertThat(r.images()).containsExactly("a b.png", "c.jpg");
        assertThat(r.simplified()).isFalse();

        var external = HtmlToMarkdown.convert("<p>Mira <img src=\"https://x.org/y.png\"></p>");
        assertThat(external.markdown()).isEqualTo("Mira");
        assertThat(external.images()).isEmpty();
        assertThat(external.simplified()).isTrue();
    }

    @Test
    void scriptsAndStylesAreRemovedAndOtherTagsKeepTheirText() {
        var r = HtmlToMarkdown.convert("<style>p{}</style><script>alert(1)</script><h3>Título</h3><p>ok <u>sub</u></p>");
        assertThat(r.markdown()).isEqualTo("Título\n\nok sub");
        assertThat(r.simplified()).isTrue();

        var spans = HtmlToMarkdown.convert("<div><span lang=\"es\">hola</span></div><div>chao</div>");
        assertThat(spans.markdown()).isEqualTo("hola\n\nchao");
        assertThat(spans.simplified()).isFalse();
    }

    @Test
    void textThatIsNotHtmlStaysReadable() {
        var r = HtmlToMarkdown.convert("Si a < b y b > c, entonces 2<3. <!-- nota -->Fin");
        assertThat(r.markdown()).isEqualTo("Si a < b y b > c, entonces 2<3. Fin");
    }

    @Test
    void plainTextForOptions() {
        assertThat(HtmlToMarkdown.plain("<p>4</p>").markdown()).isEqualTo("4");
        assertThat(HtmlToMarkdown.plain("<p>4</p>").simplified()).isFalse();
        var bold = HtmlToMarkdown.plain("<p><b>Ñandú</b>&nbsp;veloz</p><p>dos</p>");
        assertThat(bold.markdown()).isEqualTo("Ñandú veloz dos");
        assertThat(bold.simplified()).isTrue();
    }

    @Test
    void hostileInputsStayLinear() {
        String ampersands = "&".repeat(2_000_000) + "amp;";
        var amps = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> HtmlToMarkdown.convert(ampersands));
        assertThat(amps.markdown()).hasSize(2_000_000).endsWith("&&");

        String unterminated = "&x".repeat(1_000_000);
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> HtmlToMarkdown.convert(unterminated));

        StringBuilder many = new StringBuilder("<img src=\"@@PLUGINFILE@@/f.png\">");
        for (int i = 0; i < 300_000; i++) many.append("<img src=\"@@PLUGINFILE@@/f").append(i).append(".png\">");
        var imgs = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> HtmlToMarkdown.convert(many.toString()));
        assertThat(imgs.images()).hasSize(6).startsWith("f.png", "f0.png");
        assertThat(imgs.simplified()).isTrue();

        String tags = "<b><i><a href='https://x.org'>".repeat(200_000) + "x" + "</a></i></b>".repeat(200_000);
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> HtmlToMarkdown.convert(tags));
        String quotes = "<a href=\"".repeat(500_000);
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> HtmlToMarkdown.convert(quotes));
    }

    @Test
    void formatsOfTheSourceText() {
        assertThat(HtmlToMarkdown.fromFormat("**ya** es Markdown", "markdown").markdown()).isEqualTo("**ya** es Markdown");
        assertThat(HtmlToMarkdown.fromFormat("texto <b>plano</b>", "plain_text").markdown()).isEqualTo("texto <b>plano</b>");
        assertThat(HtmlToMarkdown.fromFormat("línea 1\nlínea <b>2</b>", "moodle_auto_format").markdown()).isEqualTo("línea 1\nlínea **2**");
        assertThat(HtmlToMarkdown.fromFormat("línea 1\nlínea 2", "html").markdown()).isEqualTo("línea 1 línea 2");
    }
}
