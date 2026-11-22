package cloud.aulasvirtuales.lms.access;

import java.util.List;

/**
 * Class: Capabilities
 *
 * Catálogo de códigos de capacidad (permisos) de la plataforma, con forma {@code área:acción}. Son las cadenas que se usan en
 * {@code @PreAuthorize("@perm.has('...')")} y en {@link Permissions}. Una capacidad nueva debe añadirse a {@link #ALL} (el rol
 * administrador las recibe todas), a los roles por defecto que corresponda y a una migración que la inserte en la tabla
 * {@code capability} y la conceda a las instituciones ya creadas.
 */
public final class Capabilities {
    private Capabilities() { }
    public static final String TENANT_SETTINGS_MANAGE = "tenant:settings:manage";
    public static final String TENANT_DOMAINS_MANAGE = "tenant:domains:manage";
    public static final String TENANT_THEME_MANAGE = "tenant:theme:manage";
    public static final String USERS_VIEW = "users:view";
    public static final String USERS_MANAGE = "users:manage";
    public static final String ROLES_MANAGE = "roles:manage";
    public static final String ASSETS_UPLOAD = "assets:upload";
    // catálogo
    public static final String COURSE_BROWSE = "course:browse";
    public static final String COURSE_VIEW = "course:view";
    public static final String COURSE_VIEW_HIDDEN = "course:viewhidden";
    public static final String COURSE_CREATE = "course:create";
    public static final String COURSE_UPDATE = "course:update";
    public static final String COURSE_DELETE = "course:delete";
    public static final String CATEGORY_MANAGE = "category:manage";
    // matrícula
    public static final String ENROL_VIEW = "enrol:view";
    public static final String ENROL_MANAGE = "enrol:manage";
    public static final String ENROL_CONFIG = "enrol:config";
    public static final String ENROL_SELF = "enrol:self";
    public static final String COHORT_VIEW = "cohort:view";
    public static final String COHORT_MANAGE = "cohort:manage";
    // respaldos
    public static final String BACKUP_MANAGE = "backup:manage";
    public static final String BILLING_MANAGE = "billing:manage";
    public static final String MEMBERSHIP_MANAGE = "membership:manage";
    /** Solicitar y cancelar retiros de la institución (cobros C). Solo el rol {@code admin}, no los roles MANAGER personalizados. */
    public static final String WITHDRAWAL_MANAGE = "withdrawal:manage";
    /** Crear, editar y borrar eventos del calendario de toda la institución (los de un curso los gestiona quien edita el curso). */
    public static final String EVENT_MANAGE = "event:manage";
    public static final String ASSIGNMENT_GRADE = "assignment:grade";
    /** Crear, renombrar y borrar los paralelos de un curso. */
    public static final String GROUP_MANAGE = "group:manage";
    /** Ver a todos los paralelos aunque el curso los separe y el docente tenga uno asignado. */
    public static final String GROUP_ACCESS_ALL = "group:access_all";
    /** Crear, editar, cerrar, reabrir y borrar los periodos académicos de la institución. */
    public static final String PERIOD_MANAGE = "period:manage";
    /** Dar el visto bueno y ver el avance hacia el certificado de los estudiantes de un curso. */
    public static final String CERTIFICATE_ISSUE = "certificate:issue";
    /** Administrar los certificados de toda la institución. */
    public static final String CERTIFICATE_MANAGE = "certificate:manage";
    /** Ver el libro de notas de todos los cursos de la institución (solo lectura). */
    public static final String GRADES_VIEWALL = "grades:viewall";
    // portada y mantenimiento
    public static final String TENANT_SITE_MANAGE = "tenant:site:manage";
    public static final String TENANT_MAINTENANCE_MANAGE = "tenant:maintenance:manage";
    public static final String TENANT_MAINTENANCE_BYPASS = "tenant:maintenance:bypass";

    // comunidad del curso
    public static final String FORUM_VIEW = "forum:view";
    public static final String FORUM_POST = "forum:post";
    public static final String FORUM_ANNOUNCE = "forum:announce";
    public static final String FORUM_MODERATE = "forum:moderate";
    public static final String FORUM_REOPEN = "forum:reopen";

    /**
     * Constant: ALL
     *
     * Todas las capacidades de la plataforma; son las que recibe el rol de administrador al crear una institución.
     */
    public static final List<String> ALL = List.of(TENANT_SETTINGS_MANAGE, TENANT_DOMAINS_MANAGE, TENANT_THEME_MANAGE,
            USERS_VIEW, USERS_MANAGE, ROLES_MANAGE, ASSETS_UPLOAD,
            COURSE_BROWSE, COURSE_VIEW, COURSE_VIEW_HIDDEN, COURSE_CREATE, COURSE_UPDATE, COURSE_DELETE, CATEGORY_MANAGE,
            ENROL_VIEW, ENROL_MANAGE, ENROL_CONFIG, ENROL_SELF, COHORT_VIEW, COHORT_MANAGE, BACKUP_MANAGE,
            TENANT_SITE_MANAGE, TENANT_MAINTENANCE_MANAGE, TENANT_MAINTENANCE_BYPASS,
            FORUM_VIEW, FORUM_POST, FORUM_ANNOUNCE, FORUM_MODERATE, FORUM_REOPEN, BILLING_MANAGE, MEMBERSHIP_MANAGE,
            WITHDRAWAL_MANAGE, EVENT_MANAGE, ASSIGNMENT_GRADE, GROUP_MANAGE, GROUP_ACCESS_ALL,
            PERIOD_MANAGE, CERTIFICATE_ISSUE, CERTIFICATE_MANAGE,
            GRADES_VIEWALL);
}
