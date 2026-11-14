package cloud.aulasvirtuales.lms.scorm.internal.pkg;

/**
 * Topes del {@code .zip}: entradas (carpetas incluidas), bytes descomprimidos declarados y relación de compresión por entrada, que solo
 * se aplica a entradas de más de {@code ratioFloorBytes} (★ decisión 8: un relleno pequeño muy comprimible no es una bomba).
 */
public record ZipLimits(int maxEntries, long maxUnzippedBytes, int maxRatio, long ratioFloorBytes) {

    public static final ZipLimits DEFAULT = new ZipLimits(20_000, 2_147_483_648L, 200, 1_048_576L);
}
