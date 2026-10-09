package cloud.aulasvirtuales.lms.site.internal.content;

/** Constantes del documento de la portada (spec §4); un solo sitio para los límites. */
public final class SiteContent {

    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_BLOCKS = 40;
    public static final int MAX_TEXT_LENGTH = 2000;
    public static final int MAX_DOCUMENT_BYTES = 200 * 1024;
    public static final int MAX_BLOCK_ID_LENGTH = 64;

    private SiteContent() {}
}
