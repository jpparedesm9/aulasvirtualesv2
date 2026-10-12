package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Reacciones de los usuarios (forum_reaction, RLS forzada): una por usuario y mensaje. */
@Component
class ReactionStore {

    private final JdbcClient jdbc;

    ReactionStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Fija la reacción del usuario; si ya tenía una, cambia el tipo (atómico frente a dos peticiones simultáneas). */
    @Transactional
    void upsert(UUID postId, UUID userId, String kind) {
        jdbc.sql("""
                INSERT INTO forum_reaction (post_id, user_id, tenant_id, kind) VALUES (:post, :user, :tenant, :kind)
                ON CONFLICT (post_id, user_id) DO UPDATE SET kind = EXCLUDED.kind""")
                .param("post", postId).param("user", userId).param("tenant", TenantContext.require()).param("kind", kind).update();
    }

    /** Quita la reacción del usuario; sin reacción no hace nada. */
    @Transactional
    void delete(UUID postId, UUID userId) {
        jdbc.sql("DELETE FROM forum_reaction WHERE post_id = :post AND user_id = :user").param("post", postId).param("user", userId).update();
    }
}
