package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;

/**
 * Interface: DnsVerifier
 *
 * Consulta de registros DNS para verificar que una institución controla su dominio propio. La implementación por defecto usa JNDI.
 */
public interface DnsVerifier {

    /**
     * Function: txtRecords
     *
     * Registros TXT del nombre completo (sin punto final). Lista vacía si el nombre o el registro no existen.
     *
     * Parameters:
     *
     *    fqdn - Nombre completo a consultar.
     *
     * Returns:
     *
     *    Los valores TXT (las partes de un mismo registro se unen).
     *
     * Throws:
     *
     *    DnsLookupException si la consulta falla por otra causa (timeout, servidor DNS inalcanzable, SERVFAIL).
     */
    List<String> txtRecords(String fqdn);
}
