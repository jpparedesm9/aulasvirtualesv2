package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.tenancy.DnsLookupException;
import cloud.aulasvirtuales.lms.tenancy.DnsVerifier;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Component
@Primary
public class StubDnsVerifier implements DnsVerifier {
    public final Map<String, List<String>> records = new ConcurrentHashMap<>();

    /** FQDN cuya consulta falla con {@link DnsLookupException} (timeout / servidor DNS caído). */
    public final Set<String> failing = ConcurrentHashMap.newKeySet();

    @Override
    public List<String> txtRecords(String fqdn) {
        if (failing.contains(fqdn.toLowerCase())) throw new DnsLookupException("stub failure", null);
        return records.getOrDefault(fqdn.toLowerCase(), List.of());
    }
}
