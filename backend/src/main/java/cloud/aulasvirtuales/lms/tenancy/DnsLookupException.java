package cloud.aulasvirtuales.lms.tenancy;

/**
 * Class: DnsLookupException
 *
 * Infrastructure failure when querying DNS (different from "the name does not exist", which returns an empty list).
 */
public class DnsLookupException extends RuntimeException {
    public DnsLookupException(String message, Throwable cause) {
        super(message, cause);
    }
}
