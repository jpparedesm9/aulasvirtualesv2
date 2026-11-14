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
