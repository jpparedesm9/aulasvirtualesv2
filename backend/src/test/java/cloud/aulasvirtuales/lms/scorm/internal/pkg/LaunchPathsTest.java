package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** La ruta de inicio: {@code parameters} según IMS CP y {@code xml:base} + {@code href} sin salir de la raíz del paquete. */
class LaunchPathsTest {

    @Test
    void joinsParametersPerIms() {
        assertThat(LaunchPaths.join("a.html", "?p=1")).isEqualTo("a.html?p=1");
        assertThat(LaunchPaths.join("a.html?x=1", "?p=2")).isEqualTo("a.html?x=1&p=2");
        assertThat(LaunchPaths.join("a.html", "#f")).isEqualTo("a.html#f");
        assertThat(LaunchPaths.join("a.html", "p=1")).isEqualTo("a.html?p=1");
        assertThat(LaunchPaths.join("a.html", "&p=1")).isEqualTo("a.html?p=1");
        assertThat(LaunchPaths.join("a.html", "?&p=1")).isEqualTo("a.html?p=1");
        // un fragmento ya presente: el de parameters se ignora; la consulta va antes del fragmento
        assertThat(LaunchPaths.join("a.html#g", "#f")).isEqualTo("a.html#g");
        assertThat(LaunchPaths.join("a.html#g", "p=1")).isEqualTo("a.html?p=1#g");
        assertThat(LaunchPaths.join("a.html", null)).isEqualTo("a.html");
        assertThat(LaunchPaths.join("a.html", "  ")).isEqualTo("a.html");
        assertThat(LaunchPaths.join("a.html", "?")).isEqualTo("a.html");
    }

    @Test
    void resolvesXmlBaseAndDotSegments() {
        assertThat(LaunchPaths.resolve("contenido/", "m1/", "index.html")).contains("contenido/m1/index.html");
        assertThat(LaunchPaths.resolve("index.html")).contains("index.html");
        assertThat(LaunchPaths.resolve("a/./b/../c.html")).contains("a/c.html");
        assertThat(LaunchPaths.resolve("./m1/", "./index.html")).contains("m1/index.html");
        // una base sin barra final se toma como carpeta (como Moodle y los editores habituales)
        assertThat(LaunchPaths.resolve("contenido", "x.html")).contains("contenido/x.html");
        assertThat(LaunchPaths.resolve(null, "", "x.html")).contains("x.html");
        assertThat(LaunchPaths.resolve("m1\\index.html")).contains("m1/index.html");
        assertThat(LaunchPaths.resolve("u1/", "a.html?x=1")).contains("u1/a.html?x=1");
        assertThat(LaunchPaths.resolve("u1/", "a.html#f")).contains("u1/a.html#f");
        assertThat(LaunchPaths.resolve("a/", "../x.html")).contains("x.html");
    }

    @Test
    void rejectsEscapingTheRoot() {
        assertThat(LaunchPaths.resolve("../x.html")).isEmpty();
        assertThat(LaunchPaths.resolve("a/", "../../x.html")).isEmpty();
        assertThat(LaunchPaths.resolve("a/../../x.html")).isEmpty();
        assertThat(LaunchPaths.resolve("a/", "..")).isEmpty();
        assertThat(LaunchPaths.resolve("")).isEmpty();
    }

    @Test
    void stripsQueryAndFragment() {
        assertThat(LaunchPaths.pathOf("u1/a.html?x=1")).isEqualTo("u1/a.html");
        assertThat(LaunchPaths.pathOf("u1/a.html#f?no")).isEqualTo("u1/a.html");
        assertThat(LaunchPaths.pathOf("u1/a.html")).isEqualTo("u1/a.html");
    }

    @Test
    void decodesPercentEscapesOnceAndStrictly() {
        assertThat(LaunchPaths.decodeStrict("a%20b.html")).contains("a b.html");
        assertThat(LaunchPaths.decodeStrict("m%C3%B3dulo/a.html")).contains("m\u00f3dulo/a.html");
        assertThat(LaunchPaths.decodeStrict("a%2520b.html")).contains("a%20b.html");
        assertThat(LaunchPaths.decodeStrict("a+b.html")).contains("a+b.html");
        assertThat(LaunchPaths.decodeStrict("m1/index.html")).contains("m1/index.html");
        // NFD → NFC, como las rutas del .zip
        assertThat(LaunchPaths.decodeStrict("cafe\u0301.html")).contains("caf\u00e9.html");
        assertThat(LaunchPaths.decodeStrict("cafe%CC%81.html")).contains("caf\u00e9.html");
    }

    @Test
    void rejectsWhatDecodingCouldSmuggleIn() {
        assertThat(LaunchPaths.decodeStrict("%2e%2e/x.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("%2E/x.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%2Fb.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%2fb.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%5Cb.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%00.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%zz.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%2.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%C3.html")).isEmpty(); // UTF-8 incompleto
        assertThat(LaunchPaths.decodeStrict("a%FF.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a//b.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a\\b.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("")).isEmpty();
    }

    @Test
    void percentEscapesTakeOnlyAsciiHexDigits() {
        // Character.digit acepta dígitos Unicode (árabe-índicos, de ancho completo): el contrato (R15, igual que el Worker) solo [0-9A-Fa-f].
        assertThat(LaunchPaths.decodeStrict("a%\u0664\u0661.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%\uFF14\uFF11.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%4\u0661.html")).isEmpty();
        assertThat(LaunchPaths.decodeStrict("a%41%4a%4A.html")).contains("aAJJ.html");
    }

    @Test
    void absoluteReferencesAreRecognized() {
        assertThat(LaunchPaths.isAbsolute("http://example.com/a.html")).isTrue();
        assertThat(LaunchPaths.isAbsolute("HTTPS://example.com/a.html")).isTrue();
        assertThat(LaunchPaths.isAbsolute("//example.com/a.html")).isTrue();
        assertThat(LaunchPaths.isAbsolute("/a.html")).isTrue();
        assertThat(LaunchPaths.isAbsolute("javascript:alert(1)")).isTrue();
        assertThat(LaunchPaths.isAbsolute("C:/a.html")).isTrue();
        assertThat(LaunchPaths.isAbsolute("a.html")).isFalse();
        assertThat(LaunchPaths.isAbsolute("a.html?u=http://x")).isFalse();
    }
}
