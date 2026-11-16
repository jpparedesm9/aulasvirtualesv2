package cloud.aulasvirtuales.lms.support;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

/**
 * Lo que Hibernate le pide a la base desde que se crea: sentencias preparadas y conexiones tomadas (una por transacción abierta
 * fuera de otra). Los contadores son globales a la {@code SessionFactory}: sirven porque las pruebas corren sin tareas programadas.
 * No cuenta lo que {@code JdbcTemplate}/{@code JdbcClient} ejecutan por su cuenta, pero sí la conexión que toman dentro de una
 * transacción.
 */
public final class DbStats {

    private final Statistics stats;
    private final long statements;
    private final long connections;

    private DbStats(Statistics stats) {
        this.stats = stats;
        this.statements = stats.getPrepareStatementCount();
        this.connections = stats.getConnectCount();
    }

    public static DbStats start(EntityManagerFactory emf) {
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        return new DbStats(stats);
    }

    public long statements() { return stats.getPrepareStatementCount() - statements; }

    public long connections() { return stats.getConnectCount() - connections; }
}
