package cloud.aulasvirtuales.lms.shared.web;

/**
 * Rutas con trucos: las que un filtro que exime o abre por prefijo nunca debe dar por buenas (mantenimiento, verificación pública de
 * certificados con la institución suspendida). Se mira la ruta tal como llegó ({@code getRequestURI}, sin decodificar).
 */
public final class PathTricks {

    private PathTricks() { }

    /**
     * ¿Lleva la ruta segmentos de punto ({@code .} o {@code ..}), parámetros de ruta ({@code ;}), codificación porcentual ({@code %}),
     * barras invertidas o dobles? Ninguna ruta exenta legítima los usa.
     */
    public static boolean isTrick(String rawUri) {
        if (rawUri.indexOf(';') >= 0 || rawUri.indexOf('%') >= 0 || rawUri.indexOf('\\') >= 0 || rawUri.contains("//")) return true;
        for (String segment : rawUri.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) return true;
        }
        return false;
    }
}
