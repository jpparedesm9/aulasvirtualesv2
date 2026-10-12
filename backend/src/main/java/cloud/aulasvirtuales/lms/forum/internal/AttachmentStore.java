package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Adjuntos de los mensajes (forum_attachment, RLS forzada) y su regla de uso (spec §6): hasta {@value #MAX_PER_POST} por
 * mensaje; cada asset READY, de propósito {@code FORUM_ATTACHMENT}, de quien publica, de esta institución (la RLS de
 * {@link Assets#findAll} oculta los ajenos) y no adjunto ya a otro mensaje. Cualquier incumplimiento es {@code ASSET_INVALID} (422).
 */
@Component
class AttachmentStore {

    static final int MAX_PER_POST = 5;

    private final JdbcTemplate template;
    private final JdbcClient jdbc;
    private final Assets assets;

    AttachmentStore(JdbcTemplate template, Assets assets) {
        this.template = template;
        this.jdbc = JdbcClient.create(template);
        this.assets = assets;
    }

    /**
     * Valida y adjunta los assets al mensaje en la transacción en curso. Un bloqueo asesor por asset (en orden, sin interbloqueos)
     * serializa dos mensajes simultáneos que intentan reutilizar el mismo asset: el segundo ve el adjunto del primero y falla.
     */
    @Transactional
    void attach(UUID postId, List<UUID> assetIds, UUID ownerId) {
        List<UUID> ids = assetIds == null ? List.of() : assetIds;
        if (ids.isEmpty()) return;
        if (ids.size() > MAX_PER_POST) throw invalid("max " + MAX_PER_POST);
        if (ids.stream().anyMatch(Objects::isNull) || new HashSet<>(ids).size() != ids.size()) throw invalid("duplicated");
        ids.stream().sorted().forEach(this::lockAsset);
        Map<UUID, AssetView> found = assets.findAll(ids);
        for (UUID id : ids) {
            AssetView a = found.get(id);
            boolean usable = a != null && "READY".equals(a.status()) && AssetPurpose.FORUM_ATTACHMENT.name().equals(a.purpose())
                    && ownerId.equals(a.ownerUserId());
            if (!usable) throw invalid(id.toString());
        }
        if (!alreadyAttached(ids).isEmpty()) throw invalid("already attached");
        insertAll(postId, ids);
    }

    /**
     * Bloqueo asesor del asset hasta el fin de la transacción en curso. Lo comparten {@link #attach} y el barrido de huérfanos
     * ({@link ForumJobs#cleanup}); quien tome varios debe hacerlo en orden ascendente de id para no interbloquearse.
     */
    void lockAsset(UUID assetId) {
        template.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (ResultSetExtractor<Void>) rs -> null,
                "forum-attachment:" + assetId);
    }

    /** Inserta las filas en lote (sin validar: para eso está {@link #attach}). */
    @Transactional
    void insertAll(UUID postId, List<UUID> assetIds) {
        if (assetIds.isEmpty()) return;
        UUID tenantId = TenantContext.require();
        template.batchUpdate("INSERT INTO forum_attachment (post_id, asset_id, tenant_id) VALUES (?, ?, ?)", assetIds, assetIds.size(),
                (ps, assetId) -> {
                    ps.setObject(1, postId);
                    ps.setObject(2, assetId);
                    ps.setObject(3, tenantId);
                });
    }

    /** Ids de assets de cada mensaje (los mensajes sin adjuntos no aparecen), en orden estable por asset. */
    @Transactional(readOnly = true)
    Map<UUID, List<UUID>> byPosts(Collection<UUID> postIds) {
        Map<UUID, List<UUID>> out = new LinkedHashMap<>();
        if (postIds.isEmpty()) return out;
        jdbc.sql("SELECT post_id, asset_id FROM forum_attachment WHERE post_id IN (:ids) ORDER BY post_id, asset_id")
                .param("ids", postIds)
                .query(rs -> { out.computeIfAbsent(rs.getObject("post_id", UUID.class), k -> new ArrayList<>()).add(rs.getObject("asset_id", UUID.class)); });
        return out;
    }

    /** Quita las filas de adjuntos de un mensaje y devuelve sus assets (a quien llama le toca borrarlos). */
    @Transactional
    List<UUID> removeByPost(UUID postId) {
        return jdbc.sql("DELETE FROM forum_attachment WHERE post_id = :id RETURNING asset_id").param("id", postId).query(UUID.class).list();
    }

    /** Assets adjuntos a cualquier mensaje del tema. */
    @Transactional(readOnly = true)
    List<UUID> assetIdsOfTopic(UUID topicId) {
        return jdbc.sql("SELECT a.asset_id FROM forum_attachment a JOIN forum_post p ON p.id = a.post_id WHERE p.topic_id = :id")
                .param("id", topicId).query(UUID.class).list();
    }

    /**
     * Assets adjuntos a cualquier mensaje de cualquier tema del curso, en TODOS sus espacios (muro y actividades): sin filtro de
     * {@code kind} a propósito, porque el borrado del curso se lleva en cascada todos sus espacios ({@link ForumCourseCleanup}).
     */
    @Transactional(readOnly = true)
    List<UUID> assetIdsOfCourse(UUID courseId) {
        return jdbc.sql("""
                SELECT DISTINCT a.asset_id
                  FROM forum_attachment a
                  JOIN forum_post p ON p.id = a.post_id
                  JOIN forum_topic t ON t.id = p.topic_id
                  JOIN forum_space s ON s.id = t.space_id
                 WHERE s.course_id = :course""").param("course", courseId).query(UUID.class).list();
    }

    /** Assets adjuntos a cualquier mensaje de cualquier tema de UN espacio (al borrar una actividad, {@link ActivityItemCleanup}). */
    @Transactional(readOnly = true)
    List<UUID> assetIdsOfSpace(UUID spaceId) {
        return jdbc.sql("""
                SELECT DISTINCT a.asset_id
                  FROM forum_attachment a
                  JOIN forum_post p ON p.id = a.post_id
                  JOIN forum_topic t ON t.id = p.topic_id
                 WHERE t.space_id = :space""").param("space", spaceId).query(UUID.class).list();
    }

    /** De los assets dados, los que ya están adjuntos a algún mensaje. */
    @Transactional(readOnly = true)
    Set<UUID> alreadyAttached(Collection<UUID> assetIds) {
        if (assetIds.isEmpty()) return Set.of();
        return Set.copyOf(jdbc.sql("SELECT DISTINCT asset_id FROM forum_attachment WHERE asset_id IN (:ids)")
                .param("ids", assetIds).query(UUID.class).list());
    }

    private static DomainException invalid(String detail) {
        return new DomainException(ErrorCode.ASSET_INVALID, detail);
    }
}
