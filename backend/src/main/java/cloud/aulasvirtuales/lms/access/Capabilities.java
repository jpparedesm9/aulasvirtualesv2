package cloud.aulasvirtuales.lms.access;

import java.util.List;

/**
 * Class: Capabilities
 *
 * Catalog of the platform's capability codes (permissions), shaped as {@code area:action}. These are the strings used in
 * {@code @PreAuthorize("@perm.has('...')")} and in {@link Permissions}. A new capability must be added to {@link #ALL} (the admin
 * role receives all of them), to the default roles that apply and to a migration that inserts it into the {@code capability} table
 * and grants it to the institutions that already exist.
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
    // catalog
    public static final String COURSE_BROWSE = "course:browse";
    public static final String COURSE_VIEW = "course:view";
    public static final String COURSE_VIEW_HIDDEN = "course:viewhidden";
    public static final String COURSE_CREATE = "course:create";
    public static final String COURSE_UPDATE = "course:update";
    public static final String COURSE_DELETE = "course:delete";
    public static final String CATEGORY_MANAGE = "category:manage";
    // enrollment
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
    /** Request and cancel withdrawals for the institution (C charges). Only the {@code admin} role, not custom MANAGER roles. */
    public static final String WITHDRAWAL_MANAGE = "withdrawal:manage";
    /** Create, edit and delete institution-wide calendar events (a course's events are managed by whoever edits the course). */
    public static final String EVENT_MANAGE = "event:manage";
    public static final String ASSIGNMENT_GRADE = "assignment:grade";
    /** Create, rename and delete the parallels (groups) of a course. */
    public static final String GROUP_MANAGE = "group:manage";
    /** See all the parallels even when the course separates them and the teacher has one assigned. */
    public static final String GROUP_ACCESS_ALL = "group:access_all";
    /** Create, edit, close, reopen and delete the institution's academic terms. */
    public static final String PERIOD_MANAGE = "period:manage";
    /** Give the go-ahead and see the progress toward the certificate of a course's students. */
    public static final String CERTIFICATE_ISSUE = "certificate:issue";
    /** Manage the certificates of the whole institution. */
    public static final String CERTIFICATE_MANAGE = "certificate:manage";
    /** See the gradebook of all the institution's courses (read-only). */
    public static final String GRADES_VIEWALL = "grades:viewall";
    // landing page and maintenance
    public static final String TENANT_SITE_MANAGE = "tenant:site:manage";
    public static final String TENANT_MAINTENANCE_MANAGE = "tenant:maintenance:manage";
    public static final String TENANT_MAINTENANCE_BYPASS = "tenant:maintenance:bypass";

    // course community
    public static final String FORUM_VIEW = "forum:view";
    public static final String FORUM_POST = "forum:post";
    public static final String FORUM_ANNOUNCE = "forum:announce";
    public static final String FORUM_MODERATE = "forum:moderate";
    public static final String FORUM_REOPEN = "forum:reopen";

    /**
     * Constant: ALL
     *
     * All the platform's capabilities; these are the ones the admin role receives when an institution is created.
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
