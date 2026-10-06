package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;

public interface DnsVerifier {
    /**
     * Registros TXT del nombre completo (sin punto final). Lista vacía si el nombre o el registro no existen.
     *
     * @throws DnsLookupException si la consulta falla por otra causa (timeout, servidor DNS inalcanzable, SERVFAIL)
     */
    List<String> txtRecords(String fqdn);
}
