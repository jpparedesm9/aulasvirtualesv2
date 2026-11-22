package cloud.aulasvirtuales.lms.certificate.internal.render;

import cloud.aulasvirtuales.lms.certificate.internal.render.CertificateSnapshot.Signature;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.EnumMap;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

/**
 * Class: CertificateRenderer
 *
 * Dibuja el PDF de un certificado (spec frente C §5.2–§5.3, §6.5): A4 horizontal, una página, fuentes Noto incrustadas (subconjunto)
 * y QR vectorial. Es puro: sin Spring, sin base de datos y sin más E/S que leer las fuentes empaquetadas; tampoco usa AWT (la imagen
 * del servidor no tiene fuentes del sistema). Determinista: fechas del PDF = {@code issuedOn} y {@code /ID} derivado del código, así
 * que la misma foto da los mismos bytes.
 */
public final class CertificateRenderer {

    // --- papel y medidas (puntos) ---
    private static final PDRectangle PAGE = new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth());
    private static final float W = PAGE.getWidth();
    private static final float H = PAGE.getHeight();
    private static final float QR_SIZE = 76f;
    private static final float QR_X = W - 56f - QR_SIZE;
    private static final float QR_Y = 70f;
    private static final float SIGNATURE_LINE_Y = 106f;
    private static final float SIGNATURE_IMAGE_H = 46f;
    private static final float BAND_W = 170f;

    // --- colores (RGB 0..1) ---
    private static final float[] INK = {0.122f, 0.141f, 0.173f};
    private static final float[] MUTED = {0.345f, 0.376f, 0.416f};
    private static final float[] RULE = {0.620f, 0.643f, 0.671f};
    private static final float[] WHITE = {1f, 1f, 1f};
    private static final String DEFAULT_ACCENT = "#1E3A5F";

    private enum Face {
        SANS("NotoSans-Regular"), SANS_BOLD("NotoSans-Bold"), SANS_ITALIC("NotoSans-Italic"),
        SERIF("NotoSerif-Regular"), SERIF_BOLD("NotoSerif-Bold"), SERIF_ITALIC("NotoSerif-Italic");

        final String file;

        Face(String file) { this.file = file; }
    }

    /** Bytes de cada TTF, leídos una vez del classpath; cada documento carga (y subconjunta) sus propias fuentes. */
    private static final Map<Face, byte[]> FONT_BYTES = new ConcurrentHashMap<>();

    public CertificateRenderer() { }

    /**
     * Function: render
     *
     * El PDF del certificado.
     */
    public byte[] render(CertificateSnapshot s) {
        try (PDDocument doc = new PDDocument()) {
            Words words = Words.of(s.locale());
            Drawing d = new Drawing(doc, s, words);
            PDPage page = new PDPage(PAGE);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                d.draw(cs);
            }
            metadata(doc, s, words);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void metadata(PDDocument doc, CertificateSnapshot s, Words words) {
        Calendar issued = new GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.ROOT);
        issued.clear();
        // a mediodía UTC: el día del calendario es el mismo para un lector entre UTC−12 y UTC+11
        issued.set(s.issuedOn().getYear(), s.issuedOn().getMonthValue() - 1, s.issuedOn().getDayOfMonth(), 12, 0, 0);
        PDDocumentInformation info = doc.getDocumentInformation();
        info.setTitle(words.title(s.approval()) + " — " + s.participantName());
        info.setAuthor(s.institutionName());
        info.setSubject(s.courseName());
        info.setCreator("Aulas Virtuales");
        info.setCreationDate(issued);
        info.setModificationDate(issued);
        doc.getDocumentCatalog().setLanguage(words.locale.toLanguageTag());
        byte[] id = Arrays.copyOf(sha256("aulasvirtuales/certificate/" + s.code()), 16);
        COSArray ids = new COSArray();
        ids.add(new COSString(id));
        ids.add(new COSString(id));
        doc.getDocument().setDocumentID(ids);
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] fontBytes(Face face) {
        return FONT_BYTES.computeIfAbsent(face, f -> {
            String path = "/fonts/" + f.file + ".ttf";
            try (InputStream in = CertificateRenderer.class.getResourceAsStream(path)) {
                if (in == null) {
                    throw new IllegalStateException("Falta la fuente " + path);
                }
                return in.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** Un bloque de texto centrado: una o más líneas con la misma fuente y tamaño. */
    private record Block(PDFont font, float size, float[] color, float tracking, List<String> lines, float gapBefore,
                         float ruleAfter) {

        float lineHeight() { return size * 1.22f; }

        float height() { return gapBefore + lines.size() * lineHeight() + ruleAfter; }
    }

    /** El dibujo de un certificado: un objeto por render (fuentes e imágenes del documento). */
    private static final class Drawing {

        private final PDDocument doc;
        private final CertificateSnapshot s;
        private final Words words;
        private final Map<Face, PDFont> fonts = new EnumMap<>(Face.class);
        private final float[] accent;
        private final float[] titleColor;
        private final boolean serif;
        private final float left;
        private final float right;

        Drawing(PDDocument doc, CertificateSnapshot s, Words words) {
            this.doc = doc;
            this.s = s;
            this.words = words;
            this.accent = rgb(s.accentColor());
            this.titleColor = luminance(accent) > 0.45f ? INK : accent;   // un acento muy claro no se lee como texto
            this.serif = s.style() == CertificateStyle.CLASSIC;
            this.left = s.style() == CertificateStyle.BAND ? BAND_W + 50f : 70f;
            this.right = s.style() == CertificateStyle.BAND ? W - 50f : W - 70f;
        }

        float centerX() { return (left + right) / 2f; }

        float textWidth() { return Math.min(640f, right - left - 10f); }

        PDFont font(Face face) throws IOException {
            PDFont f = fonts.get(face);
            if (f == null) {
                f = PDType0Font.load(doc, new ByteArrayInputStream(fontBytes(face)));
                fonts.put(face, f);
            }
            return f;
        }

        PDFont body() throws IOException { return font(serif ? Face.SERIF : Face.SANS); }

        PDFont strong() throws IOException { return font(serif ? Face.SERIF_BOLD : Face.SANS_BOLD); }

        PDFont italic() throws IOException { return font(serif ? Face.SERIF_ITALIC : Face.SANS_ITALIC); }

        PDFont nameFont() throws IOException {
            return switch (s.style()) {
                case CLASSIC -> font(Face.SERIF_ITALIC);
                case SOBER -> font(Face.SANS);
                case MODERN, BAND -> font(Face.SANS_BOLD);
            };
        }

        void draw(PDPageContentStream cs) throws IOException {
            decoration(cs);
            boolean logoOnTop = s.style() != CertificateStyle.BAND;
            PDImageXObject logo = image(s.logoOrNull(), "logo");
            float top = H - 60f;
            if (logo != null && logoOnTop) {
                drawContained(cs, logo, centerX() - 90f, H - 108f, 180f, 56f, false);
                top = H - 124f;
            } else if (logo != null) {
                fill(cs, WHITE);
                cs.addRect(25f, H - 165f, BAND_W - 50f, BAND_W - 50f);
                cs.fill();
                drawContained(cs, logo, 37f, H - 153f, BAND_W - 74f, BAND_W - 74f, false);
            }
            float bottom = s.signatures().isEmpty() ? 150f : 162f;
            mainBlock(cs, top, bottom);
            signatures(cs);
            footer(cs);
            qr(cs);
        }

        // --- decoración por estilo ---

        void decoration(PDPageContentStream cs) throws IOException {
            switch (s.style()) {
                case CLASSIC -> {
                    stroke(cs, accent);
                    cs.setLineWidth(2.2f);
                    cs.addRect(20f, 20f, W - 40f, H - 40f);
                    cs.stroke();
                    cs.setLineWidth(0.6f);
                    cs.addRect(27f, 27f, W - 54f, H - 54f);
                    cs.stroke();
                }
                case MODERN -> {
                    fill(cs, accent);
                    cs.addRect(0f, H - 92f, 236f, 92f);
                    cs.fill();
                    cs.addRect(W - 236f, 0f, 236f, 8f);
                    cs.fill();
                }
                case BAND -> {
                    fill(cs, accent);
                    cs.addRect(0f, 0f, BAND_W, H);
                    cs.fill();
                }
                case SOBER -> { }   // la línea fina va bajo el título (mainBlock)
            }
        }

        // --- el bloque central ---

        void mainBlock(PDPageContentStream cs, float top, float bottom) throws IOException {
            float width = textWidth();
            List<Block> blocks = new ArrayList<>();
            boolean sober = s.style() == CertificateStyle.SOBER;

            String institution = s.institutionName() == null ? "" : s.institutionName().strip();
            if (!institution.isEmpty()) {
                blocks.add(block(font(Face.SANS), institution, width, 11f, 8f, 2, MUTED, 0.4f, 0f, 0f));
            }
            blocks.add(block(strong(), words.title(s.approval()), width, 26f, 16f, 2, sober ? INK : titleColor, 1.5f,
                    institution.isEmpty() ? 0f : 10f, sober ? 22f : 0f));
            blocks.add(block(serif ? italic() : body(), words.awardedTo, width, 12.5f, 10f, 1, MUTED, 0f, 18f, 0f));
            blocks.add(block(nameFont(), s.participantName(), width, serif ? 42f : 36f, 24f, 16f, 2, INK, 0f, 6f, 0f));
            if (present(s.nationalIdOrNull())) {
                blocks.add(block(body(), words.nationalId(s.nationalIdOrNull()), width, 10.5f, 8f, 1, MUTED, 0f, 4f, 0f));
            }
            blocks.add(block(body(), words.courseLine(s.approval(), s.courseName(), s.hoursOrNull()), width, 13.5f, 11f, 9f, 3,
                    INK, 0f, 14f, 0f));
            String dates = words.dateRange(s.startOrNull(), s.endOrNull());
            if (dates != null) {
                blocks.add(block(body(), dates, width, 11.5f, 9f, 1, MUTED, 0f, 4f, 0f));
            }
            String grade = s.approval() ? words.grade(s.gradePercentOrNull()) : null;
            String period = present(s.periodNameOrNull()) ? words.period(s.periodNameOrNull()) : null;
            String details = grade == null ? period : period == null ? grade : grade + " · " + period;
            if (details != null) {
                blocks.add(block(body(), details, width, 11.5f, 9f, 1, MUTED, 0f, 4f, 0f));
            }
            blocks.add(block(body(), words.issued(s.issuedOn()), width, 10.5f, 8f, 1, MUTED, 0f, 12f, 0f));

            float total = 0f;
            for (Block b : blocks) {
                total += b.height();
            }
            float slack = (top - bottom) - total;
            float cursor = slack > 0 ? top - slack * 0.35f : top;
            for (Block b : blocks) {
                cursor -= b.gapBefore();
                for (String line : b.lines()) {
                    float baseline = cursor - b.size() * 0.95f;
                    centered(cs, b.font(), b.size(), b.color(), b.tracking(), line, centerX(), baseline);
                    cursor -= b.lineHeight();
                }
                if (b.ruleAfter() > 0f) {
                    stroke(cs, accent);
                    cs.setLineWidth(0.8f);
                    float y = cursor - b.ruleAfter() / 2f;
                    cs.moveTo(centerX() - 70f, y);
                    cs.lineTo(centerX() + 70f, y);
                    cs.stroke();
                    cursor -= b.ruleAfter();
                }
            }
        }

        Block block(PDFont font, String raw, float width, float maxSize, float minSize, int maxLines, float[] color,
                    float tracking, float gapBefore, float ruleAfter) {
            return block(font, raw, width, maxSize, minSize, minSize, maxLines, color, tracking, gapBefore, ruleAfter);
        }

        /** Encoge en una línea hasta {@code wrapSize}; después parte en hasta {@code maxLines} y sigue encogiendo hasta {@code minSize}. */
        Block block(PDFont font, String raw, float width, float maxSize, float wrapSize, float minSize, int maxLines,
                    float[] color, float tracking, float gapBefore, float ruleAfter) {
            String text = FitText.printable(font, raw);
            int n = text.codePointCount(0, text.length());
            float available = width - tracking * Math.max(0, n - 1);
            FitText.Fitted fitted = FitText.fit(font, text, available, maxSize, wrapSize, minSize, maxLines);
            return new Block(font, fitted.size(), color, tracking, fitted.lines(), gapBefore, ruleAfter);
        }

        // --- firmas, pie y QR ---

        void signatures(PDPageContentStream cs) throws IOException {
            List<Signature> sigs = s.signatures();
            if (sigs.isEmpty()) {
                return;
            }
            float regionRight = QR_X - 16f;
            float slot = Math.min(180f, (regionRight - left) / sigs.size());
            float total = slot * sigs.size();
            float start = Math.max(left, Math.min(centerX() - total / 2f, regionRight - total));
            float blockW = Math.min(160f, slot - 24f);
            for (int i = 0; i < sigs.size(); i++) {
                Signature sig = sigs.get(i);
                float cx = start + slot * (i + 0.5f);
                PDImageXObject img = image(sig.image(), "firma");
                if (img != null) {
                    drawContained(cs, img, cx - blockW / 2f, SIGNATURE_LINE_Y + 3f, blockW, SIGNATURE_IMAGE_H, true);
                }
                stroke(cs, RULE);
                cs.setLineWidth(0.6f);
                cs.moveTo(cx - blockW / 2f, SIGNATURE_LINE_Y);
                cs.lineTo(cx + blockW / 2f, SIGNATURE_LINE_Y);
                cs.stroke();
                if (present(sig.name())) {
                    lines(cs, block(strong(), sig.name(), blockW, 9.5f, 7f, 1, INK, 0f, 0f, 0f), cx, SIGNATURE_LINE_Y - 12f);
                }
                if (present(sig.role())) {
                    lines(cs, block(body(), sig.role(), blockW, 8.5f, 7f, 2, MUTED, 0f, 0f, 0f), cx, SIGNATURE_LINE_Y - 23f);
                }
            }
        }

        void footer(PDPageContentStream cs) throws IOException {
            if (!present(s.footerOrNull())) {
                return;
            }
            float width = Math.min(560f, 2f * (QR_X - 16f - centerX()));
            lines(cs, block(italic(), s.footerOrNull(), width, 9f, 7f, 1, MUTED, 0f, 0f, 0f), centerX(), 44f);
        }

        void qr(PDPageContentStream cs) throws IOException {
            fill(cs, INK);
            QrDrawer.draw(cs, s.verificationUrl(), QR_X, QR_Y, QR_SIZE);
            PDFont f = font(Face.SANS_BOLD);
            String code = FitText.printable(f, s.code());
            float size = FitText.size(f, code, QR_SIZE + 20f, 8f, 5f);
            centered(cs, f, size, INK, 0.6f, code, QR_X + QR_SIZE / 2f, QR_Y - 12f);
        }

        // --- primitivas ---

        /** Las líneas del bloque centradas en {@code cx}, la primera con la línea base en {@code baseline}. */
        void lines(PDPageContentStream cs, Block b, float cx, float baseline) throws IOException {
            float y = baseline;
            for (String line : b.lines()) {
                centered(cs, b.font(), b.size(), b.color(), b.tracking(), line, cx, y);
                y -= b.lineHeight();
            }
        }

        void centered(PDPageContentStream cs, PDFont font, float size, float[] color, float tracking, String text, float cx,
                      float baseline) throws IOException {
            if (text.isEmpty()) {
                return;
            }
            int n = text.codePointCount(0, text.length());
            float width = FitText.width(font, text, size) + tracking * Math.max(0, n - 1);
            fill(cs, color);
            cs.beginText();
            cs.setFont(font, size);
            cs.setCharacterSpacing(tracking);
            cs.newLineAtOffset(cx - width / 2f, baseline);
            cs.showText(text);
            cs.endText();
        }

        /** La imagen o nulo si no hay o no se puede leer (SVG, WebP, dañada): una imagen ilegible se omite, no impide el PDF. */
        PDImageXObject image(byte[] bytes, String name) {
            if (bytes == null || bytes.length == 0) {
                return null;
            }
            try {
                return PDImageXObject.createFromByteArray(doc, bytes, name);
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        /** Dibuja la imagen dentro de la caja conservando su proporción, centrada (o apoyada abajo si {@code bottom}). */
        void drawContained(PDPageContentStream cs, PDImageXObject img, float x, float y, float w, float h, boolean bottom)
                throws IOException {
            float scale = Math.min(w / img.getWidth(), h / img.getHeight());
            float iw = img.getWidth() * scale;
            float ih = img.getHeight() * scale;
            cs.drawImage(img, x + (w - iw) / 2f, bottom ? y : y + (h - ih) / 2f, iw, ih);
        }
    }

    private static void fill(PDPageContentStream cs, float[] c) throws IOException {
        cs.setNonStrokingColor(c[0], c[1], c[2]);
    }

    private static void stroke(PDPageContentStream cs, float[] c) throws IOException {
        cs.setStrokingColor(c[0], c[1], c[2]);
    }

    private static boolean present(String s) {
        return s != null && !s.isBlank();
    }

    static float[] rgb(String hex) {
        String h = hex != null && hex.matches("#?[0-9a-fA-F]{6}") ? hex.replace("#", "") : DEFAULT_ACCENT.substring(1);
        int v = Integer.parseInt(h, 16);
        return new float[] {((v >> 16) & 0xFF) / 255f, ((v >> 8) & 0xFF) / 255f, (v & 0xFF) / 255f};
    }

    /** Luminancia relativa (WCAG) de un color sRGB. */
    static float luminance(float[] c) {
        double[] lin = new double[3];
        for (int i = 0; i < 3; i++) {
            lin[i] = c[i] <= 0.03928 ? c[i] / 12.92 : Math.pow((c[i] + 0.055) / 1.055, 2.4);
        }
        return (float) (0.2126 * lin[0] + 0.7152 * lin[1] + 0.0722 * lin[2]);
    }

    /** Los textos fijos en el idioma de la institución: inglés si el idioma es {@code en}; si no, español. */
    private static final class Words {

        final Locale locale;
        final boolean english;
        final String awardedTo;
        private final DateTimeFormatter longDate;
        private final DateTimeFormatter dayMonth;
        private final DateTimeFormatter day;

        private Words(Locale locale, boolean english) {
            this.locale = locale;
            this.english = english;
            this.awardedTo = english ? "This certificate is awarded to" : "Se otorga a";
            this.longDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale);
            this.dayMonth = DateTimeFormatter.ofPattern(english ? "MMMM d" : "d 'de' MMMM", locale);
            this.day = DateTimeFormatter.ofPattern("d", locale);
        }

        static Words of(String tag) {
            Locale requested = tag == null || tag.isBlank() ? Locale.ROOT : Locale.forLanguageTag(tag);
            if ("en".equals(requested.getLanguage())) {
                return new Words(requested, true);
            }
            return new Words("es".equals(requested.getLanguage()) ? requested : Locale.forLanguageTag("es"), false);
        }

        String title(boolean approval) {
            if (english) {
                return approval ? "CERTIFICATE OF COMPLETION" : "CERTIFICATE OF PARTICIPATION";
            }
            return approval ? "CERTIFICADO DE APROBACIÓN" : "CERTIFICADO DE PARTICIPACIÓN";
        }

        String nationalId(String id) {
            return (english ? "ID number " : "con cédula de identidad n.º ") + id.strip();
        }

        String courseLine(boolean approval, String course, BigDecimal hours) {
            String intro = english
                    ? (approval ? "for successfully completing " : "for participating in ")
                    : (approval ? "por aprobar " : "por su participación en ");
            String line = intro + course.strip();
            if (hours != null && hours.signum() > 0) {
                String n = hours.stripTrailingZeros().toPlainString();
                boolean one = hours.compareTo(BigDecimal.ONE) == 0;
                line += english
                        ? " · " + n + (one ? " hour" : " hours")
                        : " · " + n.replace('.', ',') + (one ? " hora" : " horas");
            }
            return line;
        }

        String dateRange(LocalDate start, LocalDate end) {
            if (start == null && end == null) {
                return null;
            }
            if (start == null) {
                return (english ? "until " : "hasta el ") + longDate.format(end);
            }
            if (end == null) {
                return (english ? "starting " : "desde el ") + longDate.format(start);
            }
            if (start.equals(end)) {
                return (english ? "on " : "el ") + longDate.format(start);
            }
            String from;
            if (start.getYear() != end.getYear()) {
                from = longDate.format(start);
            } else if (start.getMonth() != end.getMonth()) {
                from = dayMonth.format(start);
            } else if (english) {
                return "from " + dayMonth.format(start) + " to " + day.format(end) + ", " + end.getYear();
            } else {
                from = day.format(start);
            }
            return english ? "from " + from + " to " + longDate.format(end) : "del " + from + " al " + longDate.format(end);
        }

        String grade(Integer percent) {
            if (percent == null) {
                return null;
            }
            return english ? "Grade: " + percent + "%" : "Calificación: " + percent + " %";
        }

        String period(String name) {
            return (english ? "Academic term: " : "Periodo académico: ") + name.strip();
        }

        String issued(LocalDate date) {
            return (english ? "Issued on " : "Emitido el ") + longDate.format(date);
        }
    }
}
