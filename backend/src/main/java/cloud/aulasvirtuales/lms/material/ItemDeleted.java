package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/** Se publica (en la misma transacción) al borrar un ítem, después de borrar su archivo o su vídeo. */
public record ItemDeleted(UUID courseId, UUID itemId, ItemKind kind) { }
