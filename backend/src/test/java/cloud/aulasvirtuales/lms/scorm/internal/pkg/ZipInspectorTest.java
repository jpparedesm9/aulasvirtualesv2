package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import static cloud.aulasvirtuales.lms.scorm.ScormTestZips.Crafted.file;
import static cloud.aulasvirtuales.lms.scorm.ScormTestZips.Crafted.link;
import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.ScormTestZips;
import cloud.aulasvirtuales.lms.scorm.ScormTestZips.Crafted;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.PackageFailure.Reason;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** El directorio central del {@code .zip}: rutas inseguras, bombas, topes, carpeta raíz única y AICC, en el orden de comprobación. */
class ZipInspectorTest {

    private static final Crafted MANIFEST = file("imsmanifest.xml", "<manifest/>");

    private static Reason failure(Path zip) {
        return failure(zip, ZipLimits.DEFAULT);
    }

    private static Reason failure(Path zip, ZipLimits limits) {
        try {
            ZipInspector.inspect(zip, limits);
        } catch (PackageFailure f) {
            return f.reason();
        }
        throw new AssertionError("se esperaba un fallo");
    }

    private static Reason crafted(Crafted... entries) {
        return failure(ScormTestZips.crafted(List.of(entries)));
    }

    @Test
    void parentSegmentsAreUnsafe() {
        assertThat(crafted(MANIFEST, file("../fuera.html", "x"))).isEqualTo(Reason.UNSAFE_PATH);
        assertThat(crafted(MANIFEST, file("a/../../fuera.html", "x"))).isEqualTo(Reason.UNSAFE_PATH);
        assertThat(crafted(MANIFEST, file("a\\..\\fuera.html", "x"))).isEqualTo(Reason.UNSAFE_PATH);
        assertThat(crafted(MANIFEST, file("./a.html", "x"))).isEqualTo(Reason.UNSAFE_PATH);
        assertThat(Reason.UNSAFE_PATH.code()).isEqualTo("unsafe-path");
    }

    @Test
    void absolutePathsAreUnsafe() {
        assertThat(crafted(MANIFEST, file("/etc/x", "x"))).isEqualTo(Reason.UNSAFE_PATH);
        assertThat(crafted(MANIFEST, file("C:/x", "x"))).isEqualTo(Reason.UNSAFE_PATH);
        assertThat(crafted(MANIFEST, file("C:\\x", "x"))).isEqualTo(Reason.UNSAFE_PATH);
    }

    @Test
    void symlinksAreUnsafe() {
        assertThat(crafted(MANIFEST, link("enlace.html", "/etc/passwd"))).isEqualTo(Reason.UNSAFE_PATH);
    }

    @Test
    void controlCharactersAreUnsafe() {
        assertThat(crafted(MANIFEST, file("a\u0001.html", "x"))).isEqualTo(Reason.UNSAFE_PATH);
        assertThat(crafted(MANIFEST, file("a\n.html", "x"))).isEqualTo(Reason.UNSAFE_PATH);
        assertThat(crafted(MANIFEST, file("a\u007f.html", "x"))).isEqualTo(Reason.UNSAFE_PATH);
    }

    @Test
    void duplicateNamesAreUnsafe() {
        assertThat(crafted(MANIFEST, file("m1/a.html", "x"), file("m1\\a.html", "y"))).isEqualTo(Reason.UNSAFE_PATH);
        assertThat(crafted(MANIFEST, file("a.html", "x"), file("a.html", "y"))).isEqualTo(Reason.UNSAFE_PATH);
    }

    @Test
    void overlongNamesAreUnsafe() {
        assertThat(crafted(MANIFEST, file("a/".repeat(600) + "x.html", "x"))).isEqualTo(Reason.UNSAFE_PATH);
    }

    @Test
    void backslashesAreSeparators() throws PackageFailure {
        ZipReport report = ZipInspector.inspect(ScormTestZips.crafted(List.of(MANIFEST, file("m1\\index.html", "x"))), ZipLimits.DEFAULT);

        assertThat(report.rootPrefix()).isEmpty();
        assertThat(report.files()).extracting(ZipItem::path).containsExactly("imsmanifest.xml", "m1/index.html");
        assertThat(report.files()).extracting(ZipItem::zipName).containsExactly("imsmanifest.xml", "m1\\index.html");
    }

    @Test
    void compressionBombIsTooLarge() {
        assertThat(crafted(MANIFEST, file("ceros.bin", new byte[10 * 1024 * 1024]))).isEqualTo(Reason.TOO_LARGE);
        assertThat(Reason.TOO_LARGE.code()).isEqualTo("too-large");
    }

    @Test
    void smallHighlyCompressibleFileIsAccepted() throws PackageFailure {
        ZipReport report = ZipInspector.inspect(ScormTestZips.crafted(List.of(MANIFEST, file("ceros.bin", new byte[512 * 1024]))),
                ZipLimits.DEFAULT);

        assertThat(report.files()).extracting(ZipItem::path).containsExactly("imsmanifest.xml", "ceros.bin");
        ZipItem zeros = report.files().get(1);
        assertThat(zeros.size()).isEqualTo(512 * 1024);
        assertThat(zeros.compressedSize()).isLessThan(zeros.size() / 200);
        assertThat(report.declaredUnzippedBytes()).isEqualTo(512 * 1024 + "<manifest/>".length());
    }

    @Test
    void moreThan20000EntriesIsTooManyFiles() {
        List<Crafted> entries = new ArrayList<>();
        entries.add(MANIFEST);
        for (int i = 1; i <= 20_000; i++) entries.add(file("f" + i + ".txt", "x"));
        // la ruta insegura del final no cuenta: el tope de entradas va antes
        entries.add(file("../fuera.html", "x"));

        assertThat(failure(ScormTestZips.crafted(entries))).isEqualTo(Reason.TOO_MANY_FILES);
        assertThat(Reason.TOO_MANY_FILES.code()).isEqualTo("too-many-files");
    }

    @Test
    void exactly20000IsAccepted() throws PackageFailure {
        List<Crafted> entries = new ArrayList<>();
        entries.add(MANIFEST);
        for (int i = 1; i < 20_000; i++) entries.add(file("f" + i + ".txt", "x"));

        assertThat(ZipInspector.inspect(ScormTestZips.crafted(entries), ZipLimits.DEFAULT).files()).hasSize(20_000);
    }

    @Test
    void overTheUnzippedLimitIsTooLarge() {
        Path zip = ScormTestZips.crafted(List.of(MANIFEST, file("datos.bin", new byte[2048])));

        assertThat(failure(zip, new ZipLimits(20_000, 1024, 200, 1_048_576))).isEqualTo(Reason.TOO_LARGE);
    }

    @Test
    void notAZipIsNotZip() {
        assertThat(failure(ScormTestZips.notAZip())).isEqualTo(Reason.NOT_ZIP);
        assertThat(Reason.NOT_ZIP.code()).isEqualTo("not-zip");
    }

    @Test
    void manifestAtRootOrInASingleRootFolder() throws PackageFailure {
        ZipReport atRoot = ZipInspector.inspect(ScormTestZips.zip("dos-2004-3a"), ZipLimits.DEFAULT);
        assertThat(atRoot.rootPrefix()).isEmpty();
        assertThat(atRoot.files()).extracting(ZipItem::path)
                .containsExactlyInAnyOrder("imsmanifest.xml", "m1/index.html", "m2/index.html");

        ZipReport inFolder = ZipInspector.inspect(ScormTestZips.zip("carpeta-raiz-2004"), ZipLimits.DEFAULT);
        assertThat(inFolder.rootPrefix()).isEqualTo("MiCurso/");
        assertThat(inFolder.files()).extracting(ZipItem::path)
                .containsExactlyInAnyOrder("imsmanifest.xml", "m1/index.html", "m2/index.html");
        assertThat(inFolder.files()).extracting(ZipItem::zipName)
                .containsExactlyInAnyOrder("MiCurso/imsmanifest.xml", "MiCurso/m1/index.html", "MiCurso/m2/index.html");
        assertThat(inFolder.declaredUnzippedBytes()).isEqualTo(atRoot.declaredUnzippedBytes());

        // lo que agrega «Comprimir» de macOS (__MACOSX/) no cuenta como otra carpeta raíz y no se extrae
        ZipReport mac = ZipInspector.inspect(ScormTestZips.crafted(List.of(file("MiCurso/imsmanifest.xml", "<manifest/>"),
                file("MiCurso/index.html", "x"), file("__MACOSX/MiCurso/._index.html", "y"))), ZipLimits.DEFAULT);
        assertThat(mac.rootPrefix()).isEqualTo("MiCurso/");
        assertThat(mac.files()).extracting(ZipItem::path).containsExactly("imsmanifest.xml", "index.html");
    }

    @Test
    void manifestDeeperThanOneFolderIsNoManifest() {
        assertThat(crafted(file("a/b/imsmanifest.xml", "<manifest/>"), file("a/b/index.html", "x"))).isEqualTo(Reason.NO_MANIFEST);
        // dos carpetas raíz: no hay una sola
        assertThat(crafted(file("a/imsmanifest.xml", "<manifest/>"), file("b/index.html", "x"))).isEqualTo(Reason.NO_MANIFEST);
        assertThat(crafted(file("index.html", "x"))).isEqualTo(Reason.NO_MANIFEST);
        assertThat(Reason.NO_MANIFEST.code()).isEqualTo("no-manifest");
    }

    @Test
    void aiccWithoutManifestIsUnsupported() {
        assertThat(failure(ScormTestZips.zip("aicc"))).isEqualTo(Reason.UNSUPPORTED);
        assertThat(Reason.UNSUPPORTED.code()).isEqualTo("unsupported");
    }

    @Test
    void reasonCodesFollowTheGlobalConstraints() {
        assertThat(Reason.values()).extracting(Reason::code).containsExactly("not-zip", "too-large", "too-many-files", "unsafe-path",
                "no-manifest", "bad-manifest", "no-launch", "unsupported", "quota", "storage");
    }
}
