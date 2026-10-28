package cloud.aulasvirtuales.lms.shared.error;

import java.util.Locale;
import org.springframework.http.HttpStatus;

public enum ErrorCode {
    TENANT_NOT_FOUND(HttpStatus.NOT_FOUND, "error.tenant.not-found"),
    TENANT_REQUIRED(HttpStatus.BAD_REQUEST, "error.tenant.required"),
    VALIDATION(HttpStatus.UNPROCESSABLE_CONTENT, "error.validation"),
    CONFLICT(HttpStatus.CONFLICT, "error.conflict"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "error.not-found"),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "error.unauthorized"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "error.forbidden"),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "error.auth.invalid-credentials"),
    ACCOUNT_LOCKED(HttpStatus.LOCKED, "error.auth.locked"),
    ACCOUNT_SUSPENDED(HttpStatus.FORBIDDEN, "error.auth.suspended"),
    PASSWORD_POLICY(HttpStatus.UNPROCESSABLE_CONTENT, "error.password.policy"),
    TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "error.token.invalid"),
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "error.rate-limited"),
    SLUG_TAKEN(HttpStatus.CONFLICT, "error.slug.taken"),
    SLUG_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.slug.invalid"),
    DOMAIN_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.domain.invalid"),
    DOMAIN_TAKEN(HttpStatus.CONFLICT, "error.domain.taken"),
    DOMAIN_NOT_VERIFIED(HttpStatus.CONFLICT, "error.domain.not-verified"),
    DOMAIN_VERIFICATION_FAILED(HttpStatus.UNPROCESSABLE_CONTENT, "error.domain.verification-failed"),
    THEME_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.theme.invalid"),
    ASSET_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.asset.invalid"),
    STORAGE_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "error.storage.not-configured"),
    ENROLMENT_KEY_INVALID(HttpStatus.FORBIDDEN, "error.enrolment.key-invalid"),
    ENROLMENT_CLOSED(HttpStatus.CONFLICT, "error.enrolment.closed"),
    ENROLMENT_FULL(HttpStatus.CONFLICT, "error.enrolment.full"),
    ENROLMENT_PROTECTED(HttpStatus.CONFLICT, "error.enrolment.protected"),
    BACKUP_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.backup.invalid"),
    BACKUP_BUSY(HttpStatus.CONFLICT, "error.backup.busy"),
    QUOTA_EXCEEDED(HttpStatus.CONFLICT, "error.quota.exceeded"),
    UPLOAD_TOO_LARGE(HttpStatus.UNPROCESSABLE_CONTENT, "error.upload.too-large"),
    LINK_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.link.invalid"),
    MEDIA_NOT_CONFIGURED(HttpStatus.CONFLICT, "error.media.not-configured"),
    VIDEO_NOT_READY(HttpStatus.CONFLICT, "error.media.video-not-ready"),
    MEDIA_PROVIDER_ERROR(HttpStatus.BAD_GATEWAY, "error.media.provider"),
    VIDEO_FORMAT_UNSUPPORTED(HttpStatus.UNPROCESSABLE_CONTENT, "error.media.video-format"),
    VIDEO_UPLOAD_NOT_VISIBLE(HttpStatus.CONFLICT, "error.video.upload-not-visible"),
    VIDEO_UPLOAD_EXPIRED(HttpStatus.GONE, "error.video.upload-expired"),
    VIDEO_UPLOAD_NOT_PENDING(HttpStatus.CONFLICT, "error.video.upload-not-pending"),
    VIDEO_ANALYSIS_NOT_ENABLED(HttpStatus.CONFLICT, "error.video.analysis-not-enabled"),
    VIDEO_ANALYSIS_EXISTS(HttpStatus.CONFLICT, "error.video.analysis-exists"),
    VIDEO_ANALYSIS_BUDGET_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "error.video.analysis-budget"),
    VIDEO_SEARCH_NOT_READY(HttpStatus.SERVICE_UNAVAILABLE, "error.video.search-not-ready"),
    VERSION_CONFLICT(HttpStatus.CONFLICT, "error.site.version-conflict"),
    MAINTENANCE(HttpStatus.SERVICE_UNAVAILABLE, "error.maintenance"),
    AI_NOT_CONFIGURED(HttpStatus.CONFLICT, "error.ai.not-configured"),
    AI_BUSY(HttpStatus.SERVICE_UNAVAILABLE, "error.ai.busy"),
    AI_PROVIDER_ERROR(HttpStatus.BAD_GATEWAY, "error.ai.provider"),
    AI_INPUT_TOO_LARGE(HttpStatus.UNPROCESSABLE_CONTENT, "error.ai.input-too-large"),
    FORUM_READ_ONLY(HttpStatus.CONFLICT, "error.forum.read-only"),
    FORUM_POLICY(HttpStatus.CONFLICT, "error.forum.policy"),
    FORUM_REPORT_TOO_LARGE(HttpStatus.UNPROCESSABLE_CONTENT, "error.forum.report-too-large"),
    ASSIGNMENT_CLOSED(HttpStatus.CONFLICT, "error.assignment.closed"),
    ASSIGNMENT_LOCKED(HttpStatus.CONFLICT, "error.assignment.locked"),
    PLAN_LIMIT_REACHED(HttpStatus.CONFLICT, "error.billing.plan-limit"),
    AI_NOT_IN_PLAN(HttpStatus.FORBIDDEN, "error.billing.ai-not-in-plan"),
    PAYPAL_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "error.billing.paypal-not-configured"),
    PAYPAL_ERROR(HttpStatus.BAD_GATEWAY, "error.billing.paypal"),
    COUPON_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.billing.coupon-invalid"),
    COUPON_NOT_APPLICABLE(HttpStatus.CONFLICT, "error.billing.coupon-not-applicable"),
    BILLING_STATE(HttpStatus.CONFLICT, "error.billing.state"),
    MEMBERSHIP_CLOSED(HttpStatus.CONFLICT, "error.membership.closed"),
    MEMBERSHIP_EXISTS(HttpStatus.CONFLICT, "error.membership.exists"),
    MEMBERSHIP_NOT_IN_PLAN(HttpStatus.CONFLICT, "error.membership.not-in-plan"),
    WITHDRAWAL_STATE(HttpStatus.CONFLICT, "error.withdrawal.state"),
    WITHDRAWAL_OPEN(HttpStatus.CONFLICT, "error.withdrawal.open"),
    WITHDRAWAL_INSUFFICIENT(HttpStatus.CONFLICT, "error.withdrawal.insufficient"),
    WITHDRAWAL_BELOW_MIN(HttpStatus.UNPROCESSABLE_CONTENT, "error.withdrawal.below-min"),
    WITHDRAWAL_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "error.withdrawal.unavailable"),
    WITHDRAWAL_TERMS_CHANGED(HttpStatus.CONFLICT, "error.withdrawal.terms-changed"),
    EVENT_INVALID_WINDOW(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.invalid-window"),
    EVENT_LOCATION_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.location-invalid"),
    EVENT_LOCATION_REQUIRED(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.location-required"),
    EVENT_TIMEZONE_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.timezone-invalid"),
    EVENT_COVER_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.cover-invalid"),
    EVENT_RECURRENCE_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.recurrence-invalid"),
    EVENT_SCOPE_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.scope-invalid"),
    EVENT_ATTENDANCE_CLOSED(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.attendance-closed"),
    EVENT_COHORT_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.cohort-invalid"),
    CALENDAR_RANGE_INVALID(HttpStatus.BAD_REQUEST, "error.calendar.range-invalid"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "error.internal");

    private final HttpStatus status;
    private final String messageKey;

    ErrorCode(HttpStatus status, String messageKey) {
        this.status = status;
        this.messageKey = messageKey;
    }

    public HttpStatus status() { return status; }
    public String messageKey() { return messageKey; }
    public String slug() { return name().toLowerCase(Locale.ROOT).replace('_', '-'); }
}
