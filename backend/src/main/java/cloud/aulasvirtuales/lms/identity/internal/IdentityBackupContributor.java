package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import java.util.List;
import org.springframework.stereotype.Component;

/** Cuentas y métodos de autenticación. Los tokens de refresco y de restablecimiento se excluyen a propósito (secretos efímeros). */
@Component
class IdentityBackupContributor implements BackupContributor {
    @Override public int getOrder() { return 10; }

    @Override
    public List<BackupTable> tables() {
        return List.of(BackupTable.of("app_user", "t.created_at, t.id").withCredentialHashColumns("password_hash"),
                BackupTable.of("tenant_auth_method", "t.position, t.id"));
    }
}
