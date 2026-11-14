package cloud.aulasvirtuales.lms.material;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Consultas del material para otros módulos. */
public interface Materials {
    /** ¿Puede el usuario actual editar el material del curso ({@code course:update} en su nodo)? */
    boolean canEdit(UUID courseId);
    /** ¿Puede el usuario actual ver el material publicado del curso? */
    boolean canView(UUID courseId);
    /** Cuota efectiva y uso de archivos de la institución actual. */
    QuotaView quota();
    /**
     * Comprobación temprana de la cuota de archivos de la institución actual antes de firmar una subida de {@code sizeBytes} (la misma que
     * el material: uso READY más lo declarado por los tickets PENDING recientes). 422 {@code UPLOAD_TOO_LARGE} si supera el máximo por
     * archivo; 409 {@code QUOTA_EXCEEDED} si no cabe.
     */
    void checkFileUpload(long sizeBytes);
    /**
     * La comprobación dura de la cuota de archivos al completar una subida ya {@code READY} de {@code justCompletedBytes}: toma el bloqueo
     * asesor de la institución (hasta el fin de la transacción en curso, que es obligatoria) y comprueba el uso real, como el material al
     * completar. 409 {@code QUOTA_EXCEEDED} si no cabe, sin marcar la transacción para deshacer: quien llama borra el archivo dentro del
     * bloqueo y confirma. Orden de bloqueos: lo propio de quien llama (curso, actividad) antes que la institución.
     */
    void checkFileQuotaAfterUpload(long justCompletedBytes);
    /**
     * Crea un ítem FORUM en borrador al final de la sección. Exige {@code course:update} (403); 404 si la sección no es del curso.
     * Publicar, programar, ordenar y borrar el ítem usan las rutas normales del material.
     * La fila queda escrita (flush) en la transacción en curso: quien llama puede referenciarla por SQL en la misma transacción.
     */
    UUID createActivityItem(UUID courseId, UUID sectionId, String title);
    /** Como {@link #createActivityItem(UUID, UUID, String)} pero del tipo de actividad dado ({@link ItemKind#isActivity()}); otro tipo ⇒ {@link IllegalArgumentException}. */
    UUID createActivityItem(UUID courseId, UUID sectionId, String title, ItemKind kind);
    /**
     * Como {@link #createActivityItem(UUID, UUID, String, ItemKind)} pero en el apartado {@code block} de la unidad; nulo ⇒
     * {@link ItemBlock#defaultFor(ItemKind)} (las sobrecargas sin apartado delegan aquí con ese valor).
     */
    UUID createActivityItem(UUID courseId, UUID sectionId, String title, ItemKind kind, ItemBlock block);
    /**
     * La sección (unidad) de la institución actual con su visibilidad para los estudiantes en {@code at}; vacío si no existe. No comprueba
     * permisos: quien llama ya validó el acceso al curso.
     */
    Optional<SectionRef> section(UUID sectionId, Instant at);
    /** El ítem FORUM del curso; vacío si no existe o no es de actividad. Exige poder ver el curso. */
    Optional<ActivityItemView> activityItem(UUID courseId, UUID itemId);
    /** Como {@link #activityItem(UUID, UUID)} pero solo del tipo de actividad dado. */
    Optional<ActivityItemView> activityItem(UUID courseId, UUID itemId, ItemKind kind);
    /**
     * El ítem VIDEO del curso con el proveedor, estado y duración declarada de su vídeo; vacío si no existe, no es de este curso o no es
     * de vídeo. Misma semántica que {@link #activityItem}: exige poder ver el curso (quien llama comprueba {@link #canView} antes) y
     * {@code visibleToCurrentUser} sigue la misma regla.
     */
    Optional<VideoItemView> videoItem(UUID courseId, UUID itemId);
    /**
     * El ítem FORUM del curso solo si está visible para los estudiantes en el instante {@code at} (ítem y sección publicados, o
     * programados con su fecha alcanzada); vacío si no existe, no es de actividad o aún no es visible. Para trabajos programados:
     * no depende del usuario actual ni exige permisos ({@code visibleToCurrentUser} es siempre cierto).
     */
    Optional<ActivityItemView> liveActivityItem(UUID courseId, UUID itemId, Instant at);
    /** Como {@link #liveActivityItem(UUID, UUID, Instant)} pero solo del tipo de actividad dado. */
    Optional<ActivityItemView> liveActivityItem(UUID courseId, UUID itemId, Instant at, ItemKind kind);
    /** Renombra un ítem FORUM ({@code course:update}); 404 si no lo es. */
    void renameActivityItem(UUID courseId, UUID itemId, String title);
    /** Como {@link #renameActivityItem(UUID, UUID, String)} pero solo del tipo de actividad dado. */
    void renameActivityItem(UUID courseId, UUID itemId, String title, ItemKind kind);
    /**
     * Conocimiento de los ítems de vídeo del curso visibles para el usuario actual (editores: todos; resto: sección e ítem vivos), en el
     * orden del material; solo los que tienen conocimiento. Exige poder ver el curso (404/403 como {@link #canView}).
     */
    List<VideoKnowledgeSummary> videoKnowledge(UUID courseId);
    /**
     * Búsqueda por significado en los chunks de los vídeos del curso visibles para el usuario actual (misma regla), con un vector ya
     * calculado ({@code AiGateway.embed}, fuera de toda transacción) del modelo {@code modelId}. {@code limit} se acota a 1..20. Exige poder
     * ver el curso. Lista vacía si no hay vídeos o vectores de ese modelo.
     */
    List<VideoChunkMatch> searchVideoChunks(UUID courseId, String modelId, float[] query, int limit);
    /**
     * Convierte un asset {@code COURSE_VIDEO} ya {@code READY} (una grabación importada) en un ítem de vídeo S3 listo, en borrador, al final
     * de la sección del curso y en su apartado {@link ItemBlock#LIVE}: la misma ruta de un vídeo S3 subido (cuota de vídeo, bloqueo curso → institución). Exige poder editar el
     * curso (403); 404 si la sección no es del curso o el asset no existe, no está listo o no es de vídeo de curso; 409
     * {@code RECORDING_ALREADY_PUBLISHED} si el asset ya es el vídeo de un ítem de OTRO curso (si lo es de un ítem de este mismo curso, el reintento devuelve ese ítem: idempotente); 409 {@code QUOTA_EXCEEDED} / 422 {@code UPLOAD_TOO_LARGE}
     * si no cabe. Transaccional por sí misma: quien llama no necesita (ni debe tener) una transacción larga. Devuelve el id del ítem.
     */
    UUID publishRecording(UUID courseId, UUID sectionId, UUID assetId, String title, long sizeBytes, Integer durationSeconds, UUID createdBy);

    /**
     * Como {@link #publishRecording} pero para el sistema (la importación de una grabación termina sin ningún usuario en sesión): no exige
     * permiso de edición y el ítem nace {@code PUBLISHED} (visible a los estudiantes de inmediato) y no en borrador. Mismas reglas de
     * sección, cuota e idempotencia; {@code createdBy} es el docente que creó el evento.
     */
    UUID publishRecordingAsSystem(UUID courseId, UUID sectionId, UUID assetId, String title, long sizeBytes, Integer durationSeconds, UUID createdBy);
    /** ¿Tiene la institución actual activadas las reuniones en vídeo? {@code false} si el superadmin nunca la ha tocado. */
    boolean meetingsEnabled();
}
