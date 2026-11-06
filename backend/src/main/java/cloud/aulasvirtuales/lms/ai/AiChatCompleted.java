package cloud.aulasvirtuales.lms.ai;

import java.util.UUID;

/** Un chat (TEACHER o STUDENT) respondió con éxito desde un proveedor (no desde la caché). Lo escucha el módulo de cobros para contar la consulta. */
public record AiChatCompleted(UUID tenantId, AiSlot slot) { }
