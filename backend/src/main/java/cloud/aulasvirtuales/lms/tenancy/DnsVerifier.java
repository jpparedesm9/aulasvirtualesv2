package cloud.aulasvirtuales.lms.tenancy;

import java.util.List;

/**
 * Interface: DnsVerifier
 *
 * DNS record lookup to verify that an institution controls its own domain. The default implementation uses JNDI.
 */
public interface DnsVerifier {

    /**
     * Function: txtRecords
     *
     * TXT records of the fully qualified name (without a trailing dot). Empty list if the name or the record do not exist.
     *
     * Parameters:
     *
     *    fqdn - Fully qualified name to query.
     *
     * Returns:
     *
     *    The TXT values (the parts of a single record are joined).
     *
     * Throws:
     *
     *    DnsLookupException if the query fails for another cause (timeout, unreachable DNS server, SERVFAIL).
     */
    List<String> txtRecords(String fqdn);
}
