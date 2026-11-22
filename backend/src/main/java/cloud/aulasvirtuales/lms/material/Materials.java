package cloud.aulasvirtuales.lms.material;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: Materials
 *
 * Consultas y escrituras del material del curso para otros módulos (foros, tareas, cuestionarios, reuniones, vídeo). Implementa
 * {@code MaterialService}.
 *
 * About:
 *
 *    - *Actividad*: ítem cuyo contenido vive en otro módulo ({@link ItemKind#isActivity()}); aquí solo se crea el ítem en la unidad.
 *    - *Vivo*: ítem y sección visibles para los estudiantes a una hora dada (publicados, o programados con su fecha ya alcanzada).
 *    - Las operaciones que escriben exigen el permiso del usuario actual salvo las marcadas como del sistema; los métodos de
 *      cuota exigen transacción cuando lo indican porque toman bloqueos asesores (orden: curso antes que institución).
 */
public interface Materials {
    /**
     * Function: canEdit
     *
     * Indica si el usuario actual puede editar el material del curso ({@code course:update} en su nodo). No mira el periodo: también
     * decide lecturas de borradores.
     */
    boolean canEdit(UUID courseId);
    /**
     * Function: canView
     *
     * Indica si el usuario actual puede ver el material publicado del curso. No lanza si el curso no existe (devuelve {@code false}), para
     * no marcar como solo-reversión la transacción de quien llama.
     */
    boolean canView(UUID courseId);
    /**
     * Function: quota
     *
     * Cuota efectiva y uso de archivos y vídeo de la institución actual.
     */
    QuotaView quota();
    /**
     * Function: checkFileUpload
     *
     * Comprobación temprana de la cuota de archivos de la institución actual antes de firmar una subida (la misma que el material: uso
     * READY más lo declarado por los tickets PENDING recientes). No es una reserva atómica.
     *
     * Parameters:
     *
     *    sizeBytes - Tamaño declarado de la subida.
     *
     * Throws:
     *
     *    DomainException con {@code UPLOAD_TOO_LARGE} (422) si supera el máximo por archivo o {@code QUOTA_EXCEEDED} (409) si no cabe.
     */
    void checkFileUpload(long sizeBytes);
    /**
     * Function: checkFileQuotaAfterUpload
     *
     * La comprobación dura de la cuota de archivos al completar una subida ya {@code READY}: toma el bloqueo asesor de la institución (hasta
     * el fin de la transacción en curso, que es obligatoria) y comprueba el uso real, como el material al completar.
     *
     * Si no cabe lanza {@code QUOTA_EXCEEDED} (409) sin marcar la transacción para deshacer: quien llama borra el archivo dentro del
     * bloqueo y confirma. Orden de bloqueos: lo propio de quien llama (curso, actividad) antes que la institución.
     *
     * Parameters:
     *
     *    justCompletedBytes - Tamaño del archivo recién completado.
     */
    void checkFileQuotaAfterUpload(long justCompletedBytes);
    /**
     * Function: createActivityItem
     *
     * Crea un ítem FORUM en borrador al final de la sección. Exige {@code course:update} (403); 404 si la sección no es del curso.
     * Publicar, programar, ordenar y borrar el ítem usan las rutas normales del material. La fila queda escrita (flush) en la transacción
     * en curso: quien llama puede referenciarla por SQL en la misma transacción.
     *
     * Returns:
     *
     *    El id del ítem creado.
     */
    UUID createActivityItem(UUID courseId, UUID sectionId, String title);
    /**
     * Function: createActivityItem
     *
     * Como {@link #createActivityItem(UUID, UUID, String)} pero del tipo de actividad dado.
     *
     * Throws:
     *
     *    IllegalArgumentException si {@code kind} no es una actividad ({@link ItemKind#isActivity()}).
     */
    UUID createActivityItem(UUID courseId, UUID sectionId, String title, ItemKind kind);
    /**
     * Function: createActivityItem
     *
     * Como {@link #createActivityItem(UUID, UUID, String, ItemKind)} pero en el apartado {@code block} de la unidad; nulo usa
     * {@link ItemBlock#defaultFor(ItemKind)} (las sobrecargas sin apartado delegan aquí con ese valor).
     */
    UUID createActivityItem(UUID courseId, UUID sectionId, String title, ItemKind kind, ItemBlock block);
    /**
     * Function: section
     *
     * La sección (unidad) de la institución actual con su visibilidad para los estudiantes en {@code at}; vacío si no existe. No comprueba
     * permisos: quien llama ya validó el acceso al curso.
     */
    Optional<SectionRef> section(UUID sectionId, Instant at);
    /**
     * Function: activityItem
     *
     * El ítem FORUM del curso; vacío si no existe o no es de actividad. Exige poder ver el curso.
     */
    Optional<ActivityItemView> activityItem(UUID courseId, UUID itemId);
    /**
     * Function: activityItem
     *
     * Como {@link #activityItem(UUID, UUID)} pero solo del tipo de actividad dado.
     */
    Optional<ActivityItemView> activityItem(UUID courseId, UUID itemId, ItemKind kind);
    /**
     * Function: videoItem
     *
     * El ítem VIDEO del curso con el proveedor, estado y duración declarada de su vídeo; vacío si no existe, no es de este curso o no es de
     * vídeo. Misma semántica que {@link #activityItem}: exige poder ver el curso (quien llama comprueba {@link #canView} antes) y
     * {@code visibleToCurrentUser} sigue la misma regla.
     */
    Optional<VideoItemView> videoItem(UUID courseId, UUID itemId);
    /**
     * Function: liveActivityItem
     *
     * El ítem FORUM del curso solo si está visible para los estudiantes en el instante {@code at} (ítem y sección publicados, o programados
     * con su fecha alcanzada); vacío si no existe, no es de actividad o aún no es visible. Para trabajos programados: no depende del usuario
     * actual ni exige permisos ({@code visibleToCurrentUser} es siempre cierto).
     */
    Optional<ActivityItemView> liveActivityItem(UUID courseId, UUID itemId, Instant at);
    /**
     * Function: liveActivityItem
     *
     * Como {@link #liveActivityItem(UUID, UUID, Instant)} pero solo del tipo de actividad dado.
     */
    Optional<ActivityItemView> liveActivityItem(UUID courseId, UUID itemId, Instant at, ItemKind kind);
    /**
     * Function: renameActivityItem
     *
     * Renombra un ítem FORUM ({@code course:update}); 404 si no lo es.
     */
    void renameActivityItem(UUID courseId, UUID itemId, String title);
    /**
     * Function: renameActivityItem
     *
     * Como {@link #renameActivityItem(UUID, UUID, String)} pero solo del tipo de actividad dado.
     */
    void renameActivityItem(UUID courseId, UUID itemId, String title, ItemKind kind);
    /**
     * Function: videoKnowledge
     *
     * Conocimiento de los ítems de vídeo del curso visibles para el usuario actual (editores: todos; resto: sección e ítem vivos), en el
     * orden del material; solo los que tienen conocimiento. Exige poder ver el curso (404/403 como {@link #canView}).
     */
    List<VideoKnowledgeSummary> videoKnowledge(UUID courseId);
    /**
     * Function: searchVideoChunks
     *
     * Búsqueda por significado en los chunks de los vídeos del curso visibles para el usuario actual (misma regla), con un vector ya
     * calculado ({@code AiGateway.embed}, fuera de toda transacción) del modelo {@code modelId}. Exige poder ver el curso.
     *
     * Parameters:
     *
     *    courseId - Curso.
     *    modelId  - Modelo con el que se calculó {@code query}.
     *    query    - Vector de la consulta.
     *    limit    - Máximo de resultados; se acota a 1..20.
     *
     * Returns:
     *
     *    Aciertos; lista vacía si no hay vídeos o vectores de ese modelo.
     */
    List<VideoChunkMatch> searchVideoChunks(UUID courseId, String modelId, float[] query, int limit);
    /**
     * Function: publishRecording
     *
     * Convierte un asset {@code COURSE_VIDEO} ya {@code READY} (una grabación importada) en un ítem de vídeo S3 listo, en borrador, al final
     * de la sección del curso y en su apartado {@link ItemBlock#LIVE}: la misma ruta de un vídeo S3 subido (cuota de vídeo, bloqueo curso
     * a institución). Exige poder editar el curso (403). Transaccional por sí misma: quien llama no necesita (ni debe tener) una
     * transacción larga.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si la sección no es del curso o el asset no existe, no está listo o no es de vídeo de curso;
     *    {@code RECORDING_ALREADY_PUBLISHED} (409) si el asset ya es el vídeo de un ítem de OTRO curso (si lo es de un ítem de este mismo
     *    curso, el reintento devuelve ese ítem: idempotente); {@code QUOTA_EXCEEDED} (409) o {@code UPLOAD_TOO_LARGE} (422) si no cabe.
     *
     * Returns:
     *
     *    El id del ítem.
     */
    UUID publishRecording(UUID courseId, UUID sectionId, UUID assetId, String title, long sizeBytes, Integer durationSeconds, UUID createdBy);

    /**
     * Function: publishRecordingAsSystem
     *
     * Como {@link #publishRecording} pero para el sistema (la importación de una grabación termina sin ningún usuario en sesión): no exige
     * permiso de edición y el ítem nace {@code PUBLISHED} (visible a los estudiantes de inmediato) y no en borrador. Mismas reglas de
     * sección, cuota e idempotencia; {@code createdBy} es el docente que creó el evento.
     */
    UUID publishRecordingAsSystem(UUID courseId, UUID sectionId, UUID assetId, String title, long sizeBytes, Integer durationSeconds, UUID createdBy);
    /**
     * Function: meetingsEnabled
     *
     * Indica si la institución actual tiene activadas las reuniones en vídeo: el interruptor del superadmin o, cuando los cupos del plan se
     * imponen, el propio plan. {@code false} si el superadmin nunca la ha tocado y el plan no las incluye.
     */
    boolean meetingsEnabled();
}
