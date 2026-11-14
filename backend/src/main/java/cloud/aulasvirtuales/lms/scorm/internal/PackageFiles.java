package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Los archivos descomprimidos de un paquete en R2, bajo {@code t/<tenant>/scorm/<packageId>/}. Listar y borrar en lote solo se hace con
 * un prefijo de paquete exacto (con su {@code /} final): un prefijo vacío o de otra cosa borraría archivos ajenos, así que se rechaza
 * antes de llegar al almacén.
 */
@Component
class PackageFiles {

    private static final String UUID_RE = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final Pattern PACKAGE_PREFIX = Pattern.compile("t/" + UUID_RE + "/scorm/" + UUID_RE + "/");

    private final ObjectStorage storage;

    PackageFiles(ObjectStorage storage) {
        this.storage = storage;
    }

    static String prefix(UUID tenantId, UUID packageId) {
        return "t/" + tenantId + "/scorm/" + packageId + "/";
    }

    /** El prefijo si es el de un paquete; si no, {@link IllegalArgumentException}. */
    static String requirePackagePrefix(String prefix) {
        if (prefix == null || !PACKAGE_PREFIX.matcher(prefix).matches()) {
            throw new IllegalArgumentException("not a SCORM package prefix: " + prefix);
        }
        return prefix;
    }

    /** La clave de un archivo del paquete. */
    static String key(String prefix, String path) {
        return requirePackagePrefix(prefix) + path;
    }

    /** Borra todo lo que hay bajo el prefijo del paquete (en lotes de 1000); devuelve cuántos objetos había. */
    int deleteAll(String prefix) {
        List<String> keys = storage.listKeys(requirePackagePrefix(prefix));
        for (String k : keys) {
            if (!k.startsWith(prefix)) throw new IllegalStateException("key outside the package prefix: " + k);
        }
        storage.deleteAll(keys);
        return keys.size();
    }
}
