package cloud.aulasvirtuales.lms.shared.mail;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EmailLayoutTest {

    private static EmailLayout sample() {
        return EmailLayout.of("Colegio Andino").lang("es")
                .preheader("Resumen")
                .heading("Restablezca su contraseña")
                .text("Hola Ana,\n\nPulse el botón.")
                .detail("Usuario", "ana")
                .action("Restablecer", "https://colegio.test/reset?token=abc&x=1", "Si el botón no funciona:")
                .note("Válido 1 hora.")
                .footer("Pie en https://colegio.test/profile.");
    }

    @Test
    void theTextVersionKeepsEveryBlockInOrder() {
        EmailMessage m = sample().build("ana@colegio.test", "Asunto");

        assertThat(m.body()).isEqualTo("Hola Ana,\n\nPulse el botón.\n\nUsuario: ana\n\nRestablecer:\nhttps://colegio.test/reset?token=abc&x=1"
                + "\n\nVálido 1 hora.\n\n—\nPie en https://colegio.test/profile.");
    }

    @Test
    void theHtmlVersionHasTheBrandHeadingButtonAndFallbackLink() {
        String html = sample().build("ana@colegio.test", "Asunto").html();

        assertThat(html).startsWith("<!DOCTYPE html><html lang=\"es\">")
                .contains("Colegio Andino")
                .contains(">Restablezca su contraseña</h1>")
                .contains("href=\"https://colegio.test/reset?token=abc&amp;x=1\"")
                .contains(">Restablecer</a>")
                .contains("Si el botón no funciona:")
                .contains(">Usuario</td>").contains(">ana</td>")
                // la URL del pie es un enlace, sin el punto final
                .contains("href=\"https://colegio.test/profile\"").contains("</a>.")
                .endsWith("</html>");
    }

    @Test
    void userTextIsEscapedEverywhere() {
        String hostile = "<script>alert('x')</script> \"&";
        EmailMessage m = EmailLayout.of(hostile).heading(hostile).text(hostile).detail(hostile, hostile).note(hostile).footer(hostile)
                .preheader(hostile).build("a@b.test", "s");

        assertThat(m.html()).doesNotContain("<script>").doesNotContain("alert('x')")
                .contains("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &quot;&amp;");
        assertThat(m.body()).contains(hostile);
    }

    @Test
    void anActionThatIsNotHttpIsDropped() {
        EmailMessage m = EmailLayout.of("X").text("Hola").action("Pulse", "javascript:alert(1)", "fallback").build("a@b.test", "s");

        assertThat(m.html()).doesNotContain("javascript:").doesNotContain("Pulse");
        assertThat(m.body()).isEqualTo("Hola");
    }

    @Test
    void theSubjectLosesControlCharactersAndTheLangMustBeATag() {
        EmailMessage m = EmailLayout.of("X").lang("es\" onload=\"x").text("Hola").build("a@b.test", "Hola\r\nBcc: x@y.test");

        assertThat(m.subject()).isEqualTo("Hola Bcc: x@y.test");
        assertThat(m.html()).startsWith("<!DOCTYPE html><html lang=\"es\">");
    }

    @Test
    void lineBreaksInsideAParagraphBecomeBr() {
        String html = EmailLayout.of("X").text("uno\ndos").build("a@b.test", "s").html();

        assertThat(html).contains("uno<br>dos");
    }
}
