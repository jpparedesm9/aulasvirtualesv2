package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.tenancy.DnsVerifier;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Component
@Primary
public class StubDnsVerifier implements DnsVerifier {
    public final Map<String, List<String>> records = new ConcurrentHashMap<>();

    @Override
    public List<String> txtRecords(String fqdn) {
        return records.getOrDefault(fqdn.toLowerCase(), List.of());
    }
}
