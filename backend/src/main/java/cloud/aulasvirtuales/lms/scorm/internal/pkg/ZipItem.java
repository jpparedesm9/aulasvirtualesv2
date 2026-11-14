package cloud.aulasvirtuales.lms.scorm.internal.pkg;

/**
 * Un archivo del {@code .zip}: {@code zipName} es el nombre tal cual en el {@code .zip} (para abrir la entrada) y {@code path} la ruta
 * normalizada ({@code \} → {@code /}) sin la carpeta raíz, que es la clave bajo el prefijo del paquete. Tamaños declarados en el
 * directorio central: al extraer hay que cortar si los datos reales los superan.
 */
public record ZipItem(String zipName, String path, long size, long compressedSize) { }
