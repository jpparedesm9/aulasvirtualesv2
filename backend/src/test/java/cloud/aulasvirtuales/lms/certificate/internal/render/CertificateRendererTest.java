package cloud.aulasvirtuales.lms.certificate.internal.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import cloud.aulasvirtuales.lms.certificate.internal.render.CertificateSnapshot.Signature;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Calendar;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.Test;

/**
 * El PDF del certificado (spec frente C §5.2–§5.3, §6.5): A4 horizontal, texto extraíble, QR legible, determinista.
 * Ruling 2 de la entrega: la prueba del QR rasteriza con {@code PDFRenderer} en modo headless (el código de producción no usa AWT).
 */
class CertificateRendererTest {

    static {
        System.setProperty("java.awt.headless", "true");
    }

    static final String NAME = "María José Ñúñez Peñaherrera";
    static final String COURSE = "Introducción a la programación en Python";
    static final String CODE = "K7P3-9QX2-M4TD";
    static final String URL = "https://campus.ejemplo.edu.ec/verificar/" + CODE;

    final CertificateRenderer renderer = new CertificateRenderer();

    static CertificateSnapshot snapshot(CertificateStyle style, byte[] logo, List<Signature> signatures, String nationalId) {
        return new CertificateSnapshot("es", "APPROVAL", "Instituto Superior Tecnológico Ejemplo", NAME, nationalId,
                COURSE, new BigDecimal("40"), LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 28), 92, "2026 – II",
                LocalDate.of(2026, 11, 28), CODE, URL, style, "#1E3A5F", logo, signatures,
                "Aval: Secretaría de Educación Superior, Ciencia, Tecnología e Innovación");
    }

    static CertificateSnapshot classic() {
        return snapshot(CertificateStyle.CLASSIC, null, List.of(), null);
    }

    @Test
    void rendersOneA4LandscapePage() throws IOException {
        try (PDDocument doc = Loader.loadPDF(renderer.render(classic()))) {
            assertThat(doc.getNumberOfPages()).isEqualTo(1);
            PDPage page = doc.getPage(0);
            assertThat(page.getMediaBox().getWidth()).isCloseTo(842f, within(0.5f));
            assertThat(page.getMediaBox().getHeight()).isCloseTo(595f, within(0.5f));
        }
    }

    @Test
    void textIsExtractable() throws IOException {
        String text = text(renderer.render(classic()));
        assertThat(text).contains(NAME, COURSE, CODE, "CERTIFICADO DE APROBACIÓN", "40 horas",
                "del 3 al 28 de noviembre de 2026", "92 %", "2026 – II");

        CertificateSnapshot participation = new CertificateSnapshot("es", "PARTICIPATION", "Instituto", NAME, null, COURSE,
                null, null, null, 92, null, LocalDate.of(2026, 11, 28), CODE, URL, CertificateStyle.MODERN, "#1E3A5F",
                null, List.of(), null);
        String p = text(renderer.render(participation));
        assertThat(p).contains("CERTIFICADO DE PARTICIPACIÓN", NAME).doesNotContain("92");   // la nota solo va en aprobación

        CertificateSnapshot english = new CertificateSnapshot("en", "APPROVAL", "Institute", "Ana Pérez", null, COURSE,
                new BigDecimal("1"), LocalDate.of(2026, 10, 3), LocalDate.of(2026, 11, 28), null, null,
                LocalDate.of(2026, 11, 28), CODE, URL, CertificateStyle.SOBER, "#1E3A5F", null, List.of(), null);
        assertThat(text(renderer.render(english)))
                .contains("CERTIFICATE OF COMPLETION", "1 hour", "from October 3 to November 28, 2026",
                        "November 28, 2026");
    }

    @Test
    void qrEncodesTheVerificationUrl() throws Exception {
        for (CertificateStyle style : CertificateStyle.values()) {
            byte[] pdf = renderer.render(snapshot(style, png(400, 120), threeSignatures(), "1712345678"));
            assertThat(decodeQr(pdf)).as(style.name()).isEqualTo(URL);
        }
    }

    @Test
    void deterministic() throws Exception {
        CertificateSnapshot s = snapshot(CertificateStyle.BAND, png(300, 300), threeSignatures(), "1712345678");
        byte[] first = renderer.render(s);
        Thread.sleep(5);
        byte[] second = renderer.render(s);
        assertThat(sha256(second)).isEqualTo(sha256(first));

        try (PDDocument doc = Loader.loadPDF(first)) {
            Calendar created = doc.getDocumentInformation().getCreationDate();
            assertThat(doc.getDocumentInformation().getModificationDate().getTimeInMillis())
                    .isEqualTo(created.getTimeInMillis());
            created.setTimeZone(TimeZone.getTimeZone("America/Guayaquil"));
            assertThat(created.get(Calendar.YEAR)).isEqualTo(2026);
            assertThat(created.get(Calendar.MONTH)).isEqualTo(Calendar.NOVEMBER);
            assertThat(created.get(Calendar.DAY_OF_MONTH)).isEqualTo(28);
            COSArray id = doc.getDocument().getTrailer().getCOSArray(COSName.ID);
            assertThat(id).isNotNull();
            assertThat(id.size()).isEqualTo(2);
        }

        CertificateSnapshot otherCode = new CertificateSnapshot(s.locale(), s.type(), s.institutionName(), s.participantName(),
                s.nationalIdOrNull(), s.courseName(), s.hoursOrNull(), s.startOrNull(), s.endOrNull(), s.gradePercentOrNull(),
                s.periodNameOrNull(), s.issuedOn(), "AAAA-BBBB-CCCC", s.verificationUrl(), s.style(), s.accentColor(),
                s.logoOrNull(), s.signatures(), s.footerOrNull());
        try (PDDocument a = Loader.loadPDF(first); PDDocument b = Loader.loadPDF(renderer.render(otherCode))) {
            assertThat(b.getDocument().getTrailer().getCOSArray(COSName.ID).toString())
                    .isNotEqualTo(a.getDocument().getTrailer().getCOSArray(COSName.ID).toString());
        }
    }

    @Test
    void everyStyleRenders() throws IOException {
        byte[] logo = png(400, 120);
        for (CertificateStyle style : CertificateStyle.values()) {
            for (byte[] l : new byte[][] {null, logo}) {
                for (List<Signature> sigs : List.of(List.<Signature>of(), threeSignatures())) {
                    for (String id : new String[] {null, "1712345678"}) {
                        String label = style + " logo=" + (l != null) + " firmas=" + sigs.size() + " cédula=" + id;
                        byte[] pdf = renderer.render(snapshot(style, l, sigs, id));
                        try (PDDocument doc = Loader.loadPDF(pdf)) {
                            assertThat(doc.getNumberOfPages()).as(label).isEqualTo(1);
                            assertThat(doc.getPage(0).getResources().getXObjectNames()).as(label)
                                    .hasSize((l != null ? 1 : 0) + (int) sigs.stream().filter(g -> g.image() != null).count());
                        }
                        String text = text(pdf);
                        assertThat(text).as(label).contains(NAME, CODE, "CERTIFICADO DE APROBACIÓN");
                        if (id != null) {
                            assertThat(text).as(label).contains(id);
                        } else {
                            assertThat(text).as(label).doesNotContain("cédula");
                        }
                        if (!sigs.isEmpty()) {
                            assertThat(text).as(label).contains("Rosa Elena Quishpe", "Rectora", "Coordinador académico");
                        }
                    }
                }
            }
        }
    }

    @Test
    void missingOptionalDataOmitsLines() throws IOException {
        CertificateSnapshot bare = new CertificateSnapshot("es", "APPROVAL", "Instituto", NAME, null, COURSE, null, null, null,
                null, null, LocalDate.of(2026, 12, 1), CODE, URL, CertificateStyle.CLASSIC, null, null, List.of(), null);
        String text = text(renderer.render(bare));
        assertThat(text).contains(NAME, COURSE, "Instituto", "1 de diciembre de 2026", CODE);
        assertThat(text).doesNotContain("hora", "noviembre", " del ", "Calificación", "Periodo", "cédula", "Aval");
    }

    @Test
    void longNameAndCourseStayOnThePage() throws Exception {
        for (CertificateStyle style : CertificateStyle.values()) {
            byte[] pdf = renderer.render(longTexts(style));
            float[] box = textBox(pdf);
            assertThat(box[0]).as(style + " izquierda").isGreaterThanOrEqualTo(20f);
            assertThat(box[1]).as(style + " derecha").isLessThanOrEqualTo(822f);
            // la última línea del bloque central («Emitido el …») queda por encima de las imágenes de las firmas (y ≤ 152)
            assertThat(box[2]).as(style + " fin del bloque").isGreaterThan(152f);
            String text = text(pdf).replaceAll("\\s+", " ");
            assertThat(text).as(style.name()).contains(LONG_INSTITUTION, FitTextTest.NAME_120, LONG_COURSE.strip(), "120,5 horas",
                    "del 3 de octubre de 2025 al 28 de noviembre de 2026");
            assertThat(decodeQr(pdf)).as(style.name()).isEqualTo(URL);
        }
    }

    static final String LONG_INSTITUTION = "Instituto Superior Tecnológico Universitario de Formación Profesional, "
            + "Investigación Aplicada y Educación Continua «Juan Montalvo» de la Sierra Centro";

    static final String LONG_COURSE = ("Diplomado internacional en gestión pública, innovación educativa y transformación digital "
            + "para instituciones de educación superior con énfasis en evaluación, acreditación y calidad ").repeat(2)
            .substring(0, 255);

    /** Nombre de 120 caracteres, curso de 255, todos los datos y un pie que no cabe (spec §5.3; Review Focus 3). */
    static CertificateSnapshot longTexts(CertificateStyle style) {
        return new CertificateSnapshot("es", "APPROVAL", LONG_INSTITUTION, FitTextTest.NAME_120, "1712345678", LONG_COURSE,
                new BigDecimal("120.5"), LocalDate.of(2025, 10, 3), LocalDate.of(2026, 11, 28), 100, "2026 – II",
                LocalDate.of(2026, 11, 28), CODE, URL, style, "#B45309", png(200, 200), threeSignatures(),
                "Aval: " + "texto libre muy largo ".repeat(20));
    }

    @Test
    void unreadableImagesAreOmitted() throws IOException {
        byte[] svg = "<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes();
        CertificateSnapshot s = snapshot(CertificateStyle.CLASSIC, svg,
                List.of(new Signature(new byte[] {1, 2, 3}, "Rosa Elena Quishpe", "Rectora")), null);
        byte[] pdf = renderer.render(s);
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            assertThat(doc.getPage(0).getResources().getXObjectNames()).isEmpty();
        }
        assertThat(text(pdf)).contains("Rosa Elena Quishpe", "Rectora", NAME);
    }

    @Test
    void charactersTheFontsLackNeverBreakTheRender() throws IOException {
        CertificateSnapshot s = new CertificateSnapshot("es", "PARTICIPATION", "Instituto", "李小龍 Ana\u0007", null, COURSE, null,
                null, null, null, null, LocalDate.of(2026, 11, 28), CODE, URL, CertificateStyle.SOBER, "#zzz", null,
                List.of(new Signature(null, "\u0001", "\u0002")), "\u0003");
        String text = text(renderer.render(s));
        assertThat(text).contains("??? Ana", COURSE, CODE);
    }

    /** Muestras para la revisión visual (no es una aserción): por estilo, una normal y una con los textos más largos. */
    @Test
    void writesSamplesWhenAsked() throws IOException {
        String dir = System.getProperty("certificate.samples");
        if (dir == null) {
            return;
        }
        Files.createDirectories(Path.of(dir));
        for (CertificateStyle style : CertificateStyle.values()) {
            String name = "certificado-" + style.name().toLowerCase();
            Files.write(Path.of(dir, name + ".pdf"), renderer.render(snapshot(style, png(400, 120), threeSignatures(), "1712345678")));
            Files.write(Path.of(dir, name + "-largo.pdf"), renderer.render(longTexts(style)));
        }
    }

    // --- ayudas ---

    static List<Signature> threeSignatures() {
        return List.of(new Signature(png(240, 90), "Rosa Elena Quishpe", "Rectora"),
                new Signature(jpeg(300, 100), "Luis Andrés Ortega", "Coordinador académico"),
                new Signature(null, "Carla Méndez", "Docente del curso"));
    }

    static String text(byte[] pdf) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    /** {izquierda, derecha} de todos los glifos del texto y la línea base (desde abajo) de «Emitido el …», en puntos. */
    static float[] textBox(byte[] pdf) throws IOException {
        float[] box = {Float.MAX_VALUE, -Float.MAX_VALUE, Float.NaN};
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            PDFTextStripper stripper = new PDFTextStripper() {
                @Override
                protected void writeString(String text, List<TextPosition> positions) {
                    for (TextPosition p : positions) {
                        box[0] = Math.min(box[0], p.getXDirAdj());
                        box[1] = Math.max(box[1], p.getXDirAdj() + p.getWidthDirAdj());
                    }
                    if (text.startsWith("Emitido el") && !positions.isEmpty()) {
                        box[2] = positions.getFirst().getPageHeight() - positions.getFirst().getYDirAdj();
                    }
                }
            };
            stripper.getText(doc);
        }
        return box;
    }

    static String decodeQr(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            BufferedImage img = new PDFRenderer(doc).renderImageWithDPI(0, 150, ImageType.RGB);
            int w = img.getWidth();
            int h = img.getHeight();
            int[] px = img.getRGB(0, 0, w, h, null, 0, w);
            LuminanceSource corner = new RGBLuminanceSource(w, h, px).crop(w * 2 / 3, h * 2 / 3, w - w * 2 / 3, h - h * 2 / 3);
            return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(corner)),
                    Map.of(DecodeHintType.TRY_HARDER, Boolean.TRUE)).getText();
        }
    }

    static byte[] png(int w, int h) {
        return image(w, h, "png", BufferedImage.TYPE_INT_ARGB);
    }

    static byte[] jpeg(int w, int h) {
        return image(w, h, "jpg", BufferedImage.TYPE_INT_RGB);
    }

    static byte[] image(int w, int h, String format, int type) {
        BufferedImage img = new BufferedImage(w, h, type);
        Graphics2D g = img.createGraphics();
        if (type == BufferedImage.TYPE_INT_RGB) {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
        }
        g.setColor(new Color(30, 58, 95));
        g.fillOval(w / 10, h / 10, w * 8 / 10, h * 8 / 10);
        g.dispose();
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(img, format, out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
