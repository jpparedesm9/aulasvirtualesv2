package cloud.aulasvirtuales.lms.certificate.internal.render;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.io.IOException;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDPageContentStream;

/** El QR de verificación (spec frente C §6.5): ZXing core, nivel M, dibujado módulo a módulo como rectángulos vectoriales. */
final class QrDrawer {

    private static final Map<EncodeHintType, Object> HINTS = Map.of(
            EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET, "UTF-8",
            EncodeHintType.MARGIN, 0);

    private QrDrawer() { }

    /** La matriz de módulos, sin zona de silencio (un bit por módulo). */
    static BitMatrix matrix(String text) {
        try {
            return new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, HINTS);
        } catch (WriterException e) {
            throw new IllegalArgumentException("No se puede codificar el QR", e);
        }
    }

    /**
     * Dibuja el QR en el cuadrado de lado {@code size} con esquina inferior izquierda en ({@code x}, {@code y}) con el color de
     * relleno actual. La zona de silencio es el papel en blanco alrededor.
     */
    static void draw(PDPageContentStream cs, String text, float x, float y, float size) throws IOException {
        BitMatrix m = matrix(text);
        float module = size / m.getWidth();
        for (int row = 0; row < m.getHeight(); row++) {
            for (int col = 0; col < m.getWidth(); col++) {
                if (m.get(col, row)) {
                    cs.addRect(x + col * module, y + size - (row + 1) * module, module, module);
                }
            }
        }
        cs.fill();
    }
}
