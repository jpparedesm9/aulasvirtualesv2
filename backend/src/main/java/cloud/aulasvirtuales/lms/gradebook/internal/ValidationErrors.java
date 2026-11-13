package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.List;
import java.util.Map;

/** Error {@code VALIDATION} (422) con {@code errors:[{field, reason, …}]}. */
final class ValidationErrors {
    private ValidationErrors() { }

    static DomainException invalid(String field, String reason) {
        return new DomainException(ErrorCode.VALIDATION).withProperty("errors", List.of(Map.of("field", field, "reason", reason)));
    }

    static DomainException invalid(String field, String reason, Map<String, Object> detail) {
        Map<String, Object> error = new java.util.LinkedHashMap<>(detail);
        error.put("field", field);
        error.put("reason", reason);
        return new DomainException(ErrorCode.VALIDATION).withProperty("errors", List.of(error));
    }
}
