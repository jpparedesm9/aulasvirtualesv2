package cloud.aulasvirtuales.lms.ai;

import java.util.Map;

/**
 * Class: AiStatus
 *
 * Qué secciones tienen algún modelo activo con proveedor con credenciales, y qué proveedores tienen credenciales.
 */
public record AiStatus(boolean teacher, boolean student, boolean embedding, Map<AiProvider, Boolean> configured) {

    public AiStatus {
        configured = configured == null ? Map.of() : Map.copyOf(configured);
    }

    public AiStatus(boolean teacher, boolean student, boolean embedding) { this(teacher, student, embedding, Map.of()); }
}
