package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;

public interface DnsVerifier {
    /** Registros TXT del nombre completo (sin punto final). Lista vacía si no existe. */
    List<String> txtRecords(String fqdn);
}
