package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import cloud.aulasvirtuales.lms.scorm.ScormTestZips;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.PackageFailure.Reason;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** El manifiesto 1.2 y 2004: árbol en preorden, umbrales, {@code xml:base}, versión, organización por defecto, XXE y sin inicio. */
class ManifestParserTest {

    private static Manifest fixture(String folder) throws PackageFailure {
        Set<String> files = ScormTestZips.files(folder);
        try (InputStream in = Files.newInputStream(ScormTestZips.folder(folder).resolve("imsmanifest.xml"))) {
            return ManifestParser.parse(in, files);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Manifest inline(String xml, Set<String> files) throws PackageFailure {
        return ManifestParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), files);
    }

    private static Reason failure(String xml, Set<String> files) {
        try {
            inline(xml, files);
        } catch (PackageFailure f) {
            return f.reason();
        }
        throw new AssertionError("se esperaba un fallo");
    }

    /** Un manifiesto 1.2 de un ítem {@code I1} → {@code R1} con estos fragmentos. */
    private static String manifest12(String itemExtra, String resourceAttrs) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <manifest identifier="M" xmlns="http://www.imsproject.org/xsd/imscp_rootv1p1p2"
                    xmlns:adlcp="http://www.adlnet.org/xsd/adlcp_rootv1p2">
                  <metadata><schemaversion>1.2</schemaversion></metadata>
                  <organizations default="ORG1">
                    <organization identifier="ORG1"><title>Curso</title>
                      <item identifier="I1" identifierref="R1">%s</item>
                    </organization>
                  </organizations>
                  <resources>
                    <resource identifier="R1" type="webcontent" adlcp:scormtype="sco" %s/>
                  </resources>
                </manifest>
                """.formatted(itemExtra, resourceAttrs);
    }

    private static String launch(ManifestNode n) {
        return n.href() == null ? null : LaunchPaths.join(n.href(), n.parameters());
    }

    @Test
    void oneSco12WithMasteryAndLaunchData() throws PackageFailure {
        Manifest m = fixture("una-12");

        assertThat(m.version()).isEqualTo(ScormVersion.V12);
        assertThat(m.version().code()).isEqualTo("1.2");
        assertThat(m.title()).isEqualTo("Una lección 1.2");
        assertThat(m.nodes()).singleElement().satisfies(n -> {
            assertThat(n.identifier()).isEqualTo("I1");
            assertThat(n.parentIdentifier()).isNull();
            assertThat(n.position()).isZero();
            assertThat(n.title()).isEqualTo("Lección única");
            assertThat(n.kind()).isEqualTo(ScoKind.SCO);
            assertThat(n.href()).isEqualTo("index.html");
            assertThat(n.parameters()).isNull();
            assertThat(n.masteryScore()).isEqualByComparingTo("80");
            assertThat(n.launchData()).isEqualTo("modo=a");
            assertThat(n.completionThreshold()).isNull();
            assertThat(n.scaledPassingScore()).isNull();
        });
        assertThat(fixture("una-12-sin-maestria").nodes().getFirst().masteryScore()).isNull();
    }

    @Test
    void nestedOrganization12KeepsPreorderAndFolders() throws PackageFailure {
        List<ManifestNode> nodes = fixture("varios-12-anidado").nodes();

        assertThat(nodes).extracting(ManifestNode::identifier).containsExactly("U1", "I1", "I2", "I3");
        assertThat(nodes).extracting(ManifestNode::position).containsExactly(0, 1, 2, 3);
        assertThat(nodes).extracting(ManifestNode::kind).containsExactly(ScoKind.FOLDER, ScoKind.SCO, ScoKind.SCO, ScoKind.ASSET);
        assertThat(nodes).extracting(ManifestNode::parentIdentifier).containsExactly(null, "U1", "U1", null);
        ManifestNode folder = nodes.get(0);
        assertThat(folder.title()).isEqualTo("Unidad 1");
        assertThat(folder.href()).isNull();
        assertThat(folder.parameters()).isNull();
        assertThat(launch(nodes.get(1))).isEqualTo("u1/a.html?x=1");
        assertThat(launch(nodes.get(2))).isEqualTo("u1/b.html?p=2");
        assertThat(launch(nodes.get(3))).isEqualTo("glosario.html");
        assertThat(nodes).allSatisfy(n -> assertThat(n.masteryScore()).isNull());
    }

    @Test
    void edition3CompletionThresholdAndMinNormalizedMeasure() throws PackageFailure {
        Manifest m = fixture("dos-2004-3a");

        assertThat(m.version()).isEqualTo(ScormVersion.V2004);
        assertThat(m.version().code()).isEqualTo("2004");
        assertThat(m.nodes()).extracting(ManifestNode::href).containsExactly("m1/index.html", "m2/index.html");
        assertThat(m.nodes().get(0).completionThreshold()).isEqualByComparingTo("0.8");
        assertThat(m.nodes().get(0).scaledPassingScore()).isNull();
        assertThat(m.nodes().get(1).completionThreshold()).isNull();
        assertThat(m.nodes().get(1).scaledPassingScore()).isEqualByComparingTo("0.7");
    }

    @Test
    void edition4MinProgressMeasureAndXmlBase() throws PackageFailure {
        Manifest m = fixture("dos-2004-4a");

        assertThat(m.version()).isEqualTo(ScormVersion.V2004);
        assertThat(m.nodes()).extracting(ManifestNode::href).containsExactly("contenido/m1/index.html", "contenido/m2/index.html");
        assertThat(m.nodes()).extracting(ManifestNode::kind).containsExactly(ScoKind.SCO, ScoKind.SCO);
        assertThat(m.nodes().get(0).completionThreshold()).isEqualByComparingTo("0.6");
        assertThat(m.nodes().get(1).completionThreshold()).isNull();
    }

    @Test
    void unknownVersionFallsBackTo12() throws PackageFailure {
        Manifest m = fixture("sin-version");

        assertThat(m.version()).isEqualTo(ScormVersion.V12);
        assertThat(m.nodes()).singleElement().satisfies(n -> {
            assertThat(n.kind()).isEqualTo(ScoKind.SCO);
            assertThat(n.href()).isEqualTo("index.html");
        });
    }

    @Test
    void versionComesFromNamespacesWithoutSchemaversion() throws PackageFailure {
        String xml = manifest12("", "href=\"a.html\"").replace("<metadata><schemaversion>1.2</schemaversion></metadata>", "")
                .replace("http://www.adlnet.org/xsd/adlcp_rootv1p2", "http://www.adlnet.org/xsd/adlcp_v1p3");
        assertThat(inline(xml, Set.of("a.html")).version()).isEqualTo(ScormVersion.V2004);

        String cam = manifest12("", "href=\"a.html\"").replace(">1.2<", ">CAM 1.3<");
        assertThat(inline(cam, Set.of("a.html")).version()).isEqualTo(ScormVersion.V2004);

        String prefixed = manifest12("", "href=\"a.html\"").replace(">1.2<", ">SCORM 2004 4th Edition<");
        assertThat(inline(prefixed, Set.of("a.html")).version()).isEqualTo(ScormVersion.V2004);
    }

    @Test
    void defaultOrganizationWins() throws PackageFailure {
        Manifest m = fixture("dos-organizaciones-12");

        assertThat(m.title()).isEqualTo("Segunda organización");
        assertThat(m.nodes()).extracting(ManifestNode::identifier).containsExactly("B");
        assertThat(m.nodes().getFirst().href()).isEqualTo("b.html");

        String unknownDefault = manifest12("", "href=\"a.html\"").replace("default=\"ORG1\"", "default=\"NO-EXISTE\"");
        assertThat(inline(unknownDefault, Set.of("a.html")).nodes()).extracting(ManifestNode::identifier).containsExactly("I1");
    }

    @Test
    void doctypeAndExternalEntitiesAreRefused() {
        String external = """
                <?xml version="1.0"?>
                <!DOCTYPE manifest [ <!ENTITY xxe SYSTEM "http://127.0.0.1:9/robar"> ]>
                <manifest identifier="M"><organizations><organization identifier="O"><title>&xxe;</title>
                <item identifier="I1" identifierref="R1"><title>t</title></item></organization></organizations>
                <resources><resource identifier="R1" scormtype="sco" href="a.html"/></resources></manifest>
                """;
        String file = external.replace("http://127.0.0.1:9/robar", "file:///etc/passwd");
        String doctypeOnly = """
                <?xml version="1.0"?>
                <!DOCTYPE manifest SYSTEM "http://127.0.0.1:9/manifest.dtd">
                <manifest identifier="M"/>
                """;

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertThat(failure(external, Set.of("a.html"))).isEqualTo(Reason.BAD_MANIFEST);
            assertThat(failure(file, Set.of("a.html"))).isEqualTo(Reason.BAD_MANIFEST);
            assertThat(failure(doctypeOnly, Set.of("a.html"))).isEqualTo(Reason.BAD_MANIFEST);
        });
    }

    @Test
    void brokenXmlIsBadManifest() {
        assertThat(failure("<manifest><organizations><organization>", Set.of())).isEqualTo(Reason.BAD_MANIFEST);
        assertThat(failure("", Set.of())).isEqualTo(Reason.BAD_MANIFEST);
        assertThat(failure("<?xml version=\"1.0\"?><otraCosa/>", Set.of())).isEqualTo(Reason.BAD_MANIFEST);
        assertThat(Reason.BAD_MANIFEST.code()).isEqualTo("bad-manifest");
    }

    @Test
    void noLaunchableResourceIsNoLaunch() throws PackageFailure {
        assertThat(failure(manifest12("<title>t</title>", "href=\"no-esta.html\""), Set.of("a.html"))).isEqualTo(Reason.NO_LAUNCH);
        assertThat(failure(manifest12("<title>t</title>", "href=\"https://example.com/a.html\""), Set.of("a.html")))
                .isEqualTo(Reason.NO_LAUNCH);
        assertThat(failure(manifest12("<title>t</title>", ""), Set.of("a.html"))).isEqualTo(Reason.NO_LAUNCH);
        assertThat(failure(manifest12("<title>t</title>", "href=\"../a.html\""), Set.of("a.html"))).isEqualTo(Reason.NO_LAUNCH);
        assertThat(Reason.NO_LAUNCH.code()).isEqualTo("no-launch");

        // un SCO cuyo href no está en el .zip queda como recurso sin inicio, y otro módulo sí arranca (R1)
        String two = manifest12("<title>t</title>", "href=\"no-esta.html\"")
                .replace("</organization>", "<item identifier=\"I2\" identifierref=\"R2\"><title>dos</title></item></organization>")
                .replace("</resources>", "<resource identifier=\"R2\" adlcp:scormtype=\"sco\" href=\"a.html#inicio\"/></resources>");
        List<ManifestNode> nodes = inline(two, Set.of("a.html")).nodes();
        assertThat(nodes.get(0).kind()).isEqualTo(ScoKind.ASSET);
        assertThat(nodes.get(0).href()).isNull();
        assertThat(nodes.get(0).parameters()).isNull();
        assertThat(nodes.get(1).kind()).isEqualTo(ScoKind.SCO);
        assertThat(nodes.get(1).href()).isEqualTo("a.html#inicio");
    }

    @Test
    void percentEncodedHrefMatchesTheFile() throws PackageFailure {
        Manifest m = inline(manifest12("<title>t</title>", "href=\"mi%20leccion.html\""), Set.of("mi leccion.html"));
        assertThat(m.nodes().getFirst().href()).isEqualTo("mi%20leccion.html");
        assertThat(m.nodes().getFirst().kind()).isEqualTo(ScoKind.SCO);

        // sin %, el href se busca tal cual; en NFD encuentra el archivo en NFC
        assertThat(inline(manifest12("<title>t</title>", "href=\"mi leccion.html\""), Set.of("mi leccion.html")).nodes().getFirst()
                .launchable()).isTrue();
        assertThat(inline(manifest12("<title>t</title>", "href=\"cafe\u0301.html\""), Set.of("caf\u00e9.html")).nodes().getFirst()
                .launchable()).isTrue();
    }

    @Test
    void percentEscapesFollowTheSingleStrictContract() {
        // contrato R15: se decodifica una vez; el nombre literal con %20 no cuenta
        assertThat(failure(manifest12("<title>t</title>", "href=\"a%20b.html\""), Set.of("a%20b.html"))).isEqualTo(Reason.NO_LAUNCH);
        assertThat(failure(manifest12("<title>t</title>", "href=\"%2e%2e/x.html\""), Set.of("x.html", "../x.html")))
                .isEqualTo(Reason.NO_LAUNCH);
        assertThat(failure(manifest12("<title>t</title>", "href=\"u1%2Fa.html\""), Set.of("u1/a.html"))).isEqualTo(Reason.NO_LAUNCH);
        assertThat(failure(manifest12("<title>t</title>", "href=\"a%zz.html\""), Set.of("a%zz.html"))).isEqualTo(Reason.NO_LAUNCH);
    }

    @Test
    void xmlBaseOnTheManifestIsChained() throws PackageFailure {
        String xml = manifest12("<title>t</title>", "xml:base=\"m1/\" href=\"a.html\"")
                .replace("<manifest identifier=\"M\"", "<manifest identifier=\"M\" xml:base=\"raiz/\"")
                .replace("<resources>", "<resources xml:base=\"contenido/\">");
        assertThat(inline(xml, Set.of("raiz/contenido/m1/a.html")).nodes().getFirst().href()).isEqualTo("raiz/contenido/m1/a.html");

        String onlyManifest = manifest12("<title>t</title>", "href=\"a.html\"")
                .replace("<manifest identifier=\"M\"", "<manifest identifier=\"M\" xml:base=\"raiz/\"");
        assertThat(inline(onlyManifest, Set.of("raiz/a.html")).nodes().getFirst().href()).isEqualTo("raiz/a.html");

        String absolute = onlyManifest.replace("xml:base=\"raiz/\"", "xml:base=\"https://example.com/\"");
        assertThat(failure(absolute, Set.of("a.html"))).isEqualTo(Reason.NO_LAUNCH);
        String escaping = onlyManifest.replace("xml:base=\"raiz/\"", "xml:base=\"../\"");
        assertThat(failure(escaping, Set.of("a.html"))).isEqualTo(Reason.NO_LAUNCH);
    }

    @Test
    void valuesAreFittedToTheColumns() throws PackageFailure {
        // sin título: el identificador; maestría fuera de 0–100 y umbrales fuera de 0–1: NULL
        String xml = manifest12("<adlcp:masteryscore>150</adlcp:masteryscore>", "href=\"a.html\"");
        ManifestNode n = inline(xml, Set.of("a.html")).nodes().getFirst();
        assertThat(n.title()).isEqualTo("I1");
        assertThat(n.masteryScore()).isNull();
        assertThat(inline(manifest12("<adlcp:masteryscore>-1</adlcp:masteryscore>", "href=\"a.html\""), Set.of("a.html"))
                .nodes().getFirst().masteryScore()).isNull();
        assertThat(inline(manifest12("<adlcp:masteryscore>no</adlcp:masteryscore>", "href=\"a.html\""), Set.of("a.html"))
                .nodes().getFirst().masteryScore()).isNull();
        assertThat(inline(manifest12("<adlcp:masteryscore> 100 </adlcp:masteryscore>", "href=\"a.html\""), Set.of("a.html"))
                .nodes().getFirst().masteryScore()).isEqualByComparingTo(new BigDecimal("100"));

        String thresholds = manifest12("""
                <title>t</title>
                <adlcp:completionThreshold>1.5</adlcp:completionThreshold>
                <imsss:sequencing xmlns:imsss="http://www.imsglobal.org/xsd/imsss"><imsss:objectives>
                  <imsss:primaryObjective satisfiedByMeasure="true"><imsss:minNormalizedMeasure>-0.5</imsss:minNormalizedMeasure>
                  </imsss:primaryObjective></imsss:objectives></imsss:sequencing>
                """, "href=\"a.html\"");
        ManifestNode t = inline(thresholds, Set.of("a.html")).nodes().getFirst();
        assertThat(t.completionThreshold()).isNull();
        assertThat(t.scaledPassingScore()).isNull();

        // satisfiedByMeasure sin minNormalizedMeasure: 1.0 (valor por defecto de IMS SS); sin satisfiedByMeasure: no aplica
        String byMeasure = thresholds.replace("<imsss:minNormalizedMeasure>-0.5</imsss:minNormalizedMeasure>", "");
        assertThat(inline(byMeasure, Set.of("a.html")).nodes().getFirst().scaledPassingScore()).isEqualByComparingTo("1");
        String notByMeasure = thresholds.replace(" satisfiedByMeasure=\"true\"", "").replace("-0.5", "0.4");
        assertThat(inline(notByMeasure, Set.of("a.html")).nodes().getFirst().scaledPassingScore()).isNull();

        // títulos largos se recortan a 255
        String longTitle = manifest12("<title>" + "x".repeat(400) + "</title>", "href=\"a.html\"");
        assertThat(inline(longTitle, Set.of("a.html")).nodes().getFirst().title()).hasSize(255);
    }

    @Test
    void identifiersMustBePresentUniqueAndShort() {
        String missing = manifest12("<title>t</title>", "href=\"a.html\"").replace("identifier=\"I1\" ", "");
        String duplicated = manifest12("<title>t</title>", "href=\"a.html\"")
                .replace("</organization>", "<item identifier=\"I1\" identifierref=\"R1\"><title>otra</title></item></organization>");
        String tooLong = manifest12("<title>t</title>", "href=\"a.html\"").replace("\"I1\"", "\"" + "I".repeat(256) + "\"");

        assertThat(failure(missing, Set.of("a.html"))).isEqualTo(Reason.BAD_MANIFEST);
        assertThat(failure(duplicated, Set.of("a.html"))).isEqualTo(Reason.BAD_MANIFEST);
        assertThat(failure(tooLong, Set.of("a.html"))).isEqualTo(Reason.BAD_MANIFEST);
    }
}
