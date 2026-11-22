package cloud.aulasvirtuales.lms.tenancy;

/**
 * Class: DnsLookupException
 *
 * Fallo de infraestructura al consultar DNS (distinto de "el nombre no existe", que devuelve lista vacía).
 */
public class DnsLookupException extends RuntimeException {
    public DnsLookupException(String message, Throwable cause) {
        super(message, cause);
    }
}
