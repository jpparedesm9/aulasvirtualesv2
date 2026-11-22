package cloud.aulasvirtuales.lms.tenancy.internal.domains;

import cloud.aulasvirtuales.lms.tenancy.DnsLookupException;
import cloud.aulasvirtuales.lms.tenancy.DnsVerifier;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import javax.naming.Context;
import javax.naming.NamingEnumeration;
import javax.naming.NameNotFoundException;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.DirContext;
import javax.naming.directory.InitialDirContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: JndiDnsVerifier
 *
 * {@link DnsVerifier} con el cliente DNS de JNDI, sin dependencias. Timeout inicial de 2 s con 2 reintentos. "Nombre no existe" da lista
 * vacía; cualquier otro fallo lanza {@link DnsLookupException}.
 */
@Component
public class JndiDnsVerifier implements DnsVerifier {
    private static final Logger log = LoggerFactory.getLogger(JndiDnsVerifier.class);

    @Override
    public List<String> txtRecords(String fqdn) {
        Hashtable<String, String> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.dns.DnsContextFactory");
        env.put("com.sun.jndi.dns.timeout.initial", "2000");
        env.put("com.sun.jndi.dns.timeout.retries", "2");
        List<String> out = new ArrayList<>();
        try {
            DirContext ctx = new InitialDirContext(env);
            try {
                Attributes attrs = ctx.getAttributes(fqdn, new String[] {"TXT"});
                Attribute txt = attrs.get("TXT");
                if (txt != null) {
                    NamingEnumeration<?> values = txt.getAll();
                    while (values.hasMore()) {
                        String v = String.valueOf(values.next());
                        if (v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length() - 1);
                        out.add(v.replace("\" \"", ""));
                    }
                }
            } finally {
                ctx.close();
            }
        } catch (NameNotFoundException e) {
            log.debug("DNS TXT lookup for {}: name not found", fqdn);
            return List.of();
        } catch (NamingException e) {
            log.warn("DNS TXT lookup for {} failed: {}", fqdn, e.toString());
            throw new DnsLookupException("DNS lookup failed for " + fqdn, e);
        }
        return out;
    }
}
