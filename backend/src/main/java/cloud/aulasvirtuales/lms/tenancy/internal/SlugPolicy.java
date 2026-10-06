package cloud.aulasvirtuales.lms.tenancy.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class SlugPolicy {
    private static final Pattern SLUG = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{1,61}[a-z0-9])?$");
    private final TenancyProperties props;

    public SlugPolicy(TenancyProperties props) {
        this.props = props;
    }

    public void validate(String slug) {
        if (slug == null || slug.length() < 3 || !SLUG.matcher(slug).matches() || props.reservedSlugs().stream().anyMatch(r -> r.equalsIgnoreCase(slug))) {
            throw new DomainException(ErrorCode.SLUG_INVALID, String.valueOf(slug));
        }
    }

    public String hostnameFor(String slug) {
        return slug + "." + props.baseDomain();
    }
}
