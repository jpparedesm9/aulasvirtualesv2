package cloud.aulasvirtuales.lms.shared.error;

import java.util.Locale;
import org.springframework.http.HttpStatus;

/**
 * Enum: ErrorCode
 *
 * Catálogo de errores de negocio de toda la plataforma. Cada código fija el estado HTTP, la clave del mensaje localizado
 * (messages*.properties) y el slug del {@code type} del problema (el nombre en minúsculas con guiones). El nombre del código viaja al
 * cliente en la propiedad {@code code}, así que renombrarlo cambia el contrato con el frontend. Se lanza con {@link DomainException}.
 */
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
    /** Activar PagoPlux sin la configuración completa (o sin la pimienta del hash); los ajustes que faltan van en la propiedad {@code missing}. */
    PAGOPLUX_INCOMPLETE(HttpStatus.UNPROCESSABLE_CONTENT, "error.pagoplux.incomplete"),
    /** Crear un pedido de pago con PagoPlux apagado, sin la configuración completa o sin la pimienta del hash. */
    PAGOPLUX_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "error.pagoplux.not-configured"),
    /**
     * Crear un pedido de pago cuando ya hay uno reclamado o liquidándose de la misma institución, propósito y referencia (últimas 24 h): el
     * id de ese pedido va en la propiedad {@code intentId} para que la página de pago lo reanude en lugar de cobrar otra vez.
     */
    PAYMENT_IN_PROGRESS(HttpStatus.CONFLICT, "error.pagoplux.payment-in-progress"),
    /** Guardar un perfil de facturación más allá del tope por ámbito (spec checkout único §5.3); el tope va en el argumento. */
    BILLING_PROFILE_LIMIT(HttpStatus.CONFLICT, "error.billing.profile-limit"),
    /** Guardar o editar un perfil de facturación sin {@code SETTINGS_MASTER_KEY}: no hay con qué cifrarlo. */
    BILLING_PROFILE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "error.billing.profile-unavailable"),
    /** Reembolso del último pago de un miembro no permitido; el motivo va en la propiedad {@code reason} (spec cancelación §4.4). */
    MEMBERSHIP_REFUND_NOT_ALLOWED(HttpStatus.CONFLICT, "error.membership.refund-not-allowed"),
    MAIL_FAILED(HttpStatus.SERVICE_UNAVAILABLE, "error.mail.failed"),
    AI_QUOTA_EXCEEDED(HttpStatus.CONFLICT, "error.billing.ai-quota"),
    MEETING_QUOTA_EXCEEDED(HttpStatus.CONFLICT, "error.billing.meeting-quota"),
    TRANSCRIPTION_QUOTA_EXCEEDED(HttpStatus.CONFLICT, "error.billing.transcription-quota"),
    PACK_NOT_FOUND(HttpStatus.NOT_FOUND, "error.billing.pack-not-found"),
    MEMBERSHIP_CLOSED(HttpStatus.CONFLICT, "error.membership.closed"),
    MEMBERSHIP_EXISTS(HttpStatus.CONFLICT, "error.membership.exists"),
    MEMBERSHIP_NOT_IN_PLAN(HttpStatus.CONFLICT, "error.membership.not-in-plan"),
    WITHDRAWAL_STATE(HttpStatus.CONFLICT, "error.withdrawal.state"),
    WITHDRAWAL_OPEN(HttpStatus.CONFLICT, "error.withdrawal.open"),
    WITHDRAWAL_INSUFFICIENT(HttpStatus.CONFLICT, "error.withdrawal.insufficient"),
    WITHDRAWAL_BELOW_MIN(HttpStatus.UNPROCESSABLE_CONTENT, "error.withdrawal.below-min"),
    WITHDRAWAL_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "error.withdrawal.unavailable"),
    WITHDRAWAL_BALANCE_NEGATIVE(HttpStatus.CONFLICT, "error.withdrawal.balance-negative"),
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
    EVENT_GROUP_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.event.group-invalid"),
    CALENDAR_RANGE_INVALID(HttpStatus.BAD_REQUEST, "error.calendar.range-invalid"),
    MEETINGS_NOT_CONFIGURED(HttpStatus.CONFLICT, "error.meetings.not-configured"),
    MEETINGS_NOT_ENABLED(HttpStatus.CONFLICT, "error.meetings.not-enabled"),
    MEETING_NOT_AVAILABLE(HttpStatus.CONFLICT, "error.meeting.not-available"),
    MEETING_CLOSED(HttpStatus.CONFLICT, "error.meeting.closed"),
    MEETING_PROVIDER_ERROR(HttpStatus.BAD_GATEWAY, "error.meeting.provider-error"),
    RECORDING_NOT_READY(HttpStatus.CONFLICT, "error.recording.not-ready"),
    RECORDING_ALREADY_PUBLISHED(HttpStatus.CONFLICT, "error.recording.already-published"),
    RECORDING_PUBLISHED(HttpStatus.CONFLICT, "error.recording.published"),
    EVENT_WITHOUT_COURSE(HttpStatus.CONFLICT, "error.event.without-course"),
    GROUP_NAME_TAKEN(HttpStatus.CONFLICT, "error.group.name-taken"),
    GROUP_ID_NUMBER_TAKEN(HttpStatus.CONFLICT, "error.group.id-number-taken"),
    GROUP_MEMBERSHIP_PROTECTED(HttpStatus.CONFLICT, "error.group.membership-protected"),
    COURSE_READ_ONLY(HttpStatus.CONFLICT, "error.course.read-only"),
    CERTIFICATE_NO_GRADED_ITEMS(HttpStatus.UNPROCESSABLE_CONTENT, "error.certificate.no-graded-items"),
    CERTIFICATE_INVALID_CONFIG(HttpStatus.UNPROCESSABLE_CONTENT, "error.certificate.invalid-config"),
    CERTIFICATE_TEMPLATE_IN_USE(HttpStatus.CONFLICT, "error.certificate.template-in-use"),
    CERTIFICATE_TEMPLATE_IMAGE_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.certificate.template-image-invalid"),
    CERTIFICATE_TEMPLATE_NAME_TAKEN(HttpStatus.CONFLICT, "error.certificate.template-name-taken"),
    CERTIFICATE_ALREADY_ISSUED(HttpStatus.CONFLICT, "error.certificate.already-issued"),
    CERTIFICATE_REVOKED(HttpStatus.CONFLICT, "error.certificate.revoked"),
    CERTIFICATE_ENDORSEMENT_LOCKED(HttpStatus.CONFLICT, "error.certificate.endorsement-locked"),
    GRADEBOOK_TEMPLATE_LOCKED(HttpStatus.CONFLICT, "error.gradebook.template-locked"),
    GRADEBOOK_TEMPLATE_NOT_APPLICABLE(HttpStatus.CONFLICT, "error.gradebook.template-not-applicable"),
    GRADEBOOK_CATEGORY_IN_USE(HttpStatus.CONFLICT, "error.gradebook.category-in-use"),
    GRADEBOOK_OVERRIDE_FORBIDDEN(HttpStatus.CONFLICT, "error.gradebook.override-forbidden"),
    GRADEBOOK_CONFLICT(HttpStatus.CONFLICT, "error.gradebook.conflict"),
    GRADEBOOK_BLOCK_CLOSED(HttpStatus.CONFLICT, "error.gradebook.block-closed"),
    GRADEBOOK_BLOCK_OPEN(HttpStatus.CONFLICT, "error.gradebook.block-open"),
    GRADEBOOK_UNGRADED_SUBMISSIONS(HttpStatus.CONFLICT, "error.gradebook.ungraded-submissions"),
    GRADEBOOK_WEIGHTS_INCOMPLETE(HttpStatus.CONFLICT, "error.gradebook.weights-incomplete"),
    GRADEBOOK_OPEN_ACTIVITIES(HttpStatus.CONFLICT, "error.gradebook.open-activities"),
    QUIZ_NOT_OPEN(HttpStatus.CONFLICT, "error.quiz.not-open"),
    QUIZ_NO_ATTEMPTS_LEFT(HttpStatus.CONFLICT, "error.quiz.no-attempts-left"),
    QUIZ_PASSWORD(HttpStatus.FORBIDDEN, "error.quiz.password"),
    QUIZ_ATTEMPT_CLOSED(HttpStatus.CONFLICT, "error.quiz.attempt-closed"),
    QUIZ_STALE_ANSWER(HttpStatus.CONFLICT, "error.quiz.stale-answer"),
    QUIZ_STRUCTURE_LOCKED(HttpStatus.CONFLICT, "error.quiz.structure-locked"),
    QUIZ_NOT_ENOUGH_QUESTIONS(HttpStatus.CONFLICT, "error.quiz.not-enough-questions"),
    QUIZ_REGRADE_INCOMPATIBLE(HttpStatus.CONFLICT, "error.quiz.regrade-incompatible"),
    SCORM_UNAVAILABLE(HttpStatus.CONFLICT, "error.scorm.unavailable"),
    SCORM_NOT_READY(HttpStatus.CONFLICT, "error.scorm.not-ready"),
    SCORM_NOT_OPEN(HttpStatus.CONFLICT, "error.scorm.not-open"),
    SCORM_NO_ATTEMPTS_LEFT(HttpStatus.CONFLICT, "error.scorm.no-attempts-left"),
    SCORM_STALE_COMMIT(HttpStatus.CONFLICT, "error.scorm.stale-commit"),
    SCORM_ATTEMPT_FINISHED(HttpStatus.CONFLICT, "error.scorm.attempt-finished"),
    PERIOD_NAME_TAKEN(HttpStatus.CONFLICT, "error.period.name-taken"),
    PERIOD_CLOSED(HttpStatus.CONFLICT, "error.period.closed"),
    PERIOD_IN_USE(HttpStatus.CONFLICT, "error.period.in-use"),
    IMPORT_BUSY(HttpStatus.CONFLICT, "error.import.busy"),
    IMPORT_EXCEEDS_PLAN(HttpStatus.CONFLICT, "error.import.exceeds-plan"),
    IMPORT_FILE_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "error.import.file-invalid"),
    /** La base no dio una conexión a tiempo (pool agotado) o no responde: reintentar en unos segundos (ADR-0129). */
    SERVICE_BUSY(HttpStatus.SERVICE_UNAVAILABLE, "error.service.busy"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "error.internal");

    private final HttpStatus status;
    private final String messageKey;

    ErrorCode(HttpStatus status, String messageKey) {
        this.status = status;
        this.messageKey = messageKey;
    }

    public HttpStatus status() { return status; }
    public String messageKey() { return messageKey; }
    /**
     * Function: slug
     *
     * Returns:
     *
     *    El nombre del código en minúsculas y con guiones (p. ej. {@code slug-taken}); cierra el {@code type} del problema.
     */
    public String slug() { return name().toLowerCase(Locale.ROOT).replace('_', '-'); }
}
