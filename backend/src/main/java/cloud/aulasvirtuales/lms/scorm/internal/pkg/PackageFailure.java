package cloud.aulasvirtuales.lms.scorm.internal.pkg;

/**
 * Un paquete que no se puede usar; {@link Reason#code()} es el valor de {@code scorm_package.failure_reason} y la clave del texto
 * legible. El mensaje es solo para el registro.
 */
public final class PackageFailure extends Exception {

    /** Motivos, en el orden de la spec. */
    public enum Reason {
        NOT_ZIP("not-zip"),
        TOO_LARGE("too-large"),
        TOO_MANY_FILES("too-many-files"),
        UNSAFE_PATH("unsafe-path"),
        NO_MANIFEST("no-manifest"),
        BAD_MANIFEST("bad-manifest"),
        NO_LAUNCH("no-launch"),
        UNSUPPORTED("unsupported"),
        QUOTA("quota"),
        STORAGE("storage");

        private final String code;

        Reason(String code) { this.code = code; }

        public String code() { return code; }
    }

    private final Reason reason;

    public PackageFailure(Reason reason, String detail) {
        super(reason.code() + (detail == null || detail.isBlank() ? "" : ": " + detail));
        this.reason = reason;
    }

    public PackageFailure(Reason reason, String detail, Throwable cause) {
        this(reason, detail);
        initCause(cause);
    }

    public Reason reason() { return reason; }
}
