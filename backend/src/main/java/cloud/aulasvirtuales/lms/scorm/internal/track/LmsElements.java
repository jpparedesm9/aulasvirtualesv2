package cloud.aulasvirtuales.lms.scorm.internal.track;

import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScormVersion;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Filtra lo que un módulo intenta guardar: descarta nombres inválidos y elementos que gestiona la plataforma. */
public final class LmsElements {

    private static final Pattern NAME = Pattern.compile("^cmi\\.[A-Za-z0-9_.]{1,250}$");

    private static final Set<String> MANAGED = Set.copyOf(
            java.util.stream.Stream.concat(CmiNormalizer.managedKeys(ScormVersion.V12).stream(),
                    CmiNormalizer.managedKeys(ScormVersion.V2004).stream()).toList());

    private LmsElements() { }

    /**
     * {@code v} no se usa: se bloquea la unión de los elementos gestionados de ambas versiones.
     * Los cambios aceptados, en su orden; sin nombres inválidos, sin valores nulos y sin elementos de la plataforma. */
    public static Map<String, String> accepted(ScormVersion v, Map<String, String> changes) {
        Map<String, String> out = new LinkedHashMap<>();
        changes.forEach((k, val) -> {
            if (k != null && val != null && NAME.matcher(k).matches() && !MANAGED.contains(k)) out.put(k, val);
        });
        return java.util.Collections.unmodifiableMap(out);
    }
}
