package cloud.aulasvirtuales.lms.auth.internal.sso.repo;

import cloud.aulasvirtuales.lms.auth.internal.sso.domain.SsoFlow;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface SsoFlowRepository extends JpaRepository<SsoFlow, String> {

    /** Un solo uso: borra y devuelve el flujo en una sentencia; quien llega segundo no obtiene nada. La caducidad la juzga quien llama. */
    @Transactional
    @Query(value = "DELETE FROM sso_flow WHERE state_hash = :stateHash RETURNING *", nativeQuery = true)
    Optional<SsoFlow> consumeByStateHash(@Param("stateHash") String stateHash);

    @Transactional
    @Modifying
    @Query("delete from SsoFlow f where f.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}
