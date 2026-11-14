package cloud.aulasvirtuales.lms.scorm.internal.pkg;

/** Versión del paquete; {@link #code()} es el valor de {@code scorm_package.version}. */
public enum ScormVersion {
    V12("1.2"),
    V2004("2004");

    private final String code;

    ScormVersion(String code) { this.code = code; }

    public String code() { return code; }
}
