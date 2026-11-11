package cloud.aulasvirtuales.lms.userimport.internal;

import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Pone bienvenidas en la cola persistida de la institución del contexto; las entrega {@link WelcomeJobs}. */
@Component
public class WelcomeQueue {

    /** Resultado de «Enviar bienvenida»: cuántas cuentas quedan con su bienvenida en cola y cuántas se saltaron. */
    public record Requested(int queued, int skipped) { }

    private final JdbcTemplate jdbc;
    private final UserAccounts accounts;

    WelcomeQueue(JdbcTemplate jdbc, UserAccounts accounts) {
        this.jdbc = jdbc;
        this.accounts = accounts;
    }

    /**
     * Encola una bienvenida por cuenta (ids de la institución del contexto). Una cuenta que ya tiene una pendiente no entra dos veces
     * (índice único parcial; {@code ON CONFLICT DO NOTHING} lo hace seguro frente a llamadas concurrentes). Participa en la
     * transacción del llamador: si se deshace, no queda nada encolado.
     *
     * @param jobId trabajo de carga que la origina, o {@code null} («Enviar bienvenida»)
     * @return cuántas entraron
     */
    @Transactional
    public int enqueue(Collection<UUID> userIds, UUID jobId) {
        UUID tenantId = TenantContext.require();
        List<Object[]> rows = new ArrayList<>();
        // clock_timestamp(): en una misma transacción cada fila lleva su instante, y la entrega respeta el orden de llegada
        for (UUID userId : new LinkedHashSet<>(userIds)) rows.add(new Object[] {UUID.randomUUID(), tenantId, userId, jobId});
        int queued = 0;
        for (int n : jdbc.batchUpdate("""
                INSERT INTO welcome_queue (id, tenant_id, user_id, job_id, status, attempts, created_at)
                VALUES (?, ?, ?, ?, 'PENDING', 0, clock_timestamp())
                ON CONFLICT (user_id) WHERE status = 'PENDING' DO NOTHING""", rows)) {
            queued += n;
        }
        return queued;
    }

    /**
     * «Enviar bienvenida» desde la lista de usuarios: encola a las cuentas activas que nunca han entrado. Las demás (no activas, que ya
     * entraron, inexistentes o de otra institución) se saltan. Una cuenta que ya tenía una pendiente cuenta como en cola: le llegará
     * esa. Al entregarse, el enlace nuevo invalida los anteriores.
     */
    @Transactional
    public Requested requestWelcome(Collection<UUID> userIds) {
        LinkedHashSet<UUID> requested = new LinkedHashSet<>(userIds);
        List<UUID> eligible = accounts.findAllById(requested).stream()
                .filter(WelcomeQueue::awaitsWelcome)
                .map(UserAccount::id)
                .toList();
        enqueue(eligible, null);
        return new Requested(eligible.size(), requested.size() - eligible.size());
    }

    /** Una bienvenida solo tiene sentido para una cuenta activa que nunca ha entrado. */
    static boolean awaitsWelcome(UserAccount account) {
        return account.status() == UserAccount.UserStatusView.ACTIVE && account.lastLoginAt() == null;
    }
}
