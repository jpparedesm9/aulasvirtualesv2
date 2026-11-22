package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateEvaluator.ParticipantStatus;
import cloud.aulasvirtuales.lms.certificate.internal.EndorsementStore.Endorsement;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import cloud.aulasvirtuales.lms.gradebook.CourseGradebook;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.material.CourseCompletion;
import cloud.aulasvirtuales.lms.material.CourseCompletion.RequiredItem;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Collator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: CertificateService
 *
 * Use cases of a course's certificate with their permissions. Reading the configuration: {@code certificate:issue} or {@code course:update}
 * on the course; changing it: {@code course:update} and the course writable (spec front C §10). «Tu certificado»: only a student of the
 * course, with any enrolment status. Participant list and endorsement: {@code certificate:issue} on the course, also with the period
 * closed (spec §10); a teacher restricted to their parallels only sees and marks the students that {@link CourseGroups#visibleStudents}
 * returns for them (without the «staff» exception: Ruling 14).
 */
@Service
public class CertificateService {

    /**
     * Configuration for the management screen; {@code requiredItems}/{@code requiredAssignments}: required ones alive now (all / the
     * gradable activities, assignment or quiz: the field name is kept for contract compatibility);
     * {@code minGradePercent}: the stored one or, if the course never configured its certificate, the course's minimum grade (spec front E §10);
     * {@code gradedItems}: the gradebook has some item that counts toward the grade (what approval requires).
     */
    public record CertificateSettings(boolean participation, boolean approval, Integer minAttendancePercent, int minGradePercent,
                                      boolean requireEndorsement, int requiredItems, int requiredAssignments, boolean canConfigure,
                                      UUID templateId, boolean gradedItems) { }

    /** What the configuring user sends; null {@code minAttendancePercent} = no minimum; null {@code templateId} = the default template. */
    public record SettingsInput(boolean participation, boolean approval, Integer minAttendancePercent, Integer minGradePercent,
                                boolean requireEndorsement, UUID templateId) { }

    /** «Tu certificado»: {@link Disabled} if the course has no type enabled; otherwise, {@link MyCertificateStatus}. */
    public sealed interface MyCertificate permits Disabled, MyCertificateStatus { }

    public record Disabled(boolean enabled) implements MyCertificate { }

    /**
     * {@code grade}: null if the course does not have approval enabled; {@code participationCertificate}/{@code approvalCertificate}: the most
     * recent of each type (the valid one or, if there is none, the last revoked one), null if there is none.
     */
    public record MyCertificateStatus(boolean enabled, Outcome participation, Outcome approval, int requiredDone, int requiredTotal,
                                      List<PendingItem> pending, AttendanceView attendance, GradeView grade, boolean requireEndorsement,
                                      boolean endorsed, IssuedRef participationCertificate,
                                      IssuedRef approvalCertificate) implements MyCertificate { }

    public record PendingItem(UUID itemId, String title) { }

    public record AttendanceView(int held, int attended, Integer percent, Integer minPercent) { }

    /**
     * The gradebook's official grade. {@code percent}: truncated integer, null with no grade; {@code ungraded}: ungraded submissions that
     * count; {@code awaitingSubmission}: the rest of what is pending (unsubmitted assignments, published manual cells left empty).
     */
    public record GradeView(Integer percent, int minPercent, int ungraded, int awaitingSubmission) { }

    /** Participant list; {@code restricted}: the viewer only sees those in their parallels. */
    public record ParticipantsView(boolean restricted, List<ParticipantRow> rows) { }

    /**
     * A student of the course with their status. {@code enrolmentStatus}: {@code ACTIVE}, {@code SUSPENDED} or {@code EXPIRED};
     * {@code grade}: null if the course does not have approval enabled; {@code endorsedBy}: name of whoever gave the endorsement;
     * {@code participationCertificate}/{@code approvalCertificate}: the most recent of each type (the valid one or, if there is none, the
     * last revoked one), null if there is none.
     */
    public record ParticipantRow(UUID userId, String displayName, String username, List<GroupRef> groups, String enrolmentStatus,
                                 int requiredDone, int requiredTotal, AttendanceSummary attendance, GradeSummary grade, boolean endorsed,
                                 String endorsedBy, Instant endorsedAt, Outcome participation, Outcome approval,
                                 IssuedRef participationCertificate, IssuedRef approvalCertificate) { }

    public record AttendanceSummary(int held, int attended, Integer percent) { }

    public record GradeSummary(Integer percent, int ungraded, int awaitingSubmission) { }

    /** Values of {@code state} in the list; absent or {@code all} = no filter. */
    private static final Map<String, Outcome> STATE_FILTERS = Map.of("qualified", Outcome.QUALIFIED,
            "awaiting-endorsement", Outcome.AWAITING_ENDORSEMENT, "awaiting-grading", Outcome.AWAITING_GRADING,
            "in-progress", Outcome.IN_PROGRESS, "not-reached", Outcome.NOT_REACHED);

    private final Courses courses;
    private final Permissions permissions;
    private final Enrollments enrollments;
    private final CourseCompletion completion;
    private final CertificateConfigStore configs;
    private final CertificateEvaluator evaluator;
    private final CertificateClock clock;
    private final CourseGroups groups;
    private final UserAccounts accounts;
    private final EndorsementStore endorsements;
    private final TemplateStore templates;
    private final IssuedStore issued;
    private final CertificateTriggers triggers;
    private final CourseGradebook gradebook;

    CertificateService(Courses courses, Permissions permissions, Enrollments enrollments, CourseCompletion completion,
                       CertificateConfigStore configs, CertificateEvaluator evaluator, CertificateClock clock, CourseGroups groups,
                       UserAccounts accounts, EndorsementStore endorsements, TemplateStore templates, IssuedStore issued,
                       CertificateTriggers triggers, CourseGradebook gradebook) {
        this.courses = courses;
        this.permissions = permissions;
        this.enrollments = enrollments;
        this.completion = completion;
        this.configs = configs;
        this.evaluator = evaluator;
        this.clock = clock;
        this.groups = groups;
        this.accounts = accounts;
        this.endorsements = endorsements;
        this.templates = templates;
        this.issued = issued;
        this.triggers = triggers;
        this.gradebook = gradebook;
    }

    /**
     * Function: settings
     *
     * The course's certificate configuration. Requires {@code course:update} or {@code certificate:issue} on the course (403); {@code canConfigure}
     * only for whoever edits and with the course writable. A course with no configuration returns the disabled one, with the default
     * minimum grade ({@link #defaultMinGrade}) taken from the course's.
     */
    @Transactional(readOnly = true)
    public CertificateSettings settings(UUID courseId) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        boolean editor = permissions.has(me, Capabilities.COURSE_UPDATE, course.nodeId());
        if (!editor && !permissions.has(me, Capabilities.CERTIFICATE_ISSUE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        CertificateConfig config = configs.find(courseId)
                .orElseGet(() -> CertificateConfig.disabled(courseId, defaultMinGrade(gradebook.passingPercent(courseId))));
        return view(config, templateOf(courseId), completion.requiredLiveItems(courseId, clock.now()), editor && !course.readOnly(),
                gradebook.hasGradedItems(courseId, clock.now()));
    }

    /**
     * Function: defaultMinGrade
     *
     * The course's minimum grade as the certificate's minimum: rounded up to the integer (the certificate never asks for less than the course; 65.5 %
     * ⇒ 66) and within 1..100.
     */
    static int defaultMinGrade(BigDecimal coursePassingPercent) {
        int rounded = coursePassingPercent.setScale(0, RoundingMode.CEILING).min(BigDecimal.valueOf(100)).intValueExact();
        return Math.max(1, rounded);
    }

    /**
     * Function: configure
     *
     * Permission (403), then closed period (409), then values (422).
     */
    @Transactional
    public CertificateSettings configure(UUID courseId, SettingsInput in) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        if (!permissions.has(me, Capabilities.COURSE_UPDATE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        course.requireWritable();
        if (in.minGradePercent() == null || !percent(in.minGradePercent())
                || (in.minAttendancePercent() != null && !percent(in.minAttendancePercent()))) {
            throw new DomainException(ErrorCode.CERTIFICATE_INVALID_CONFIG);
        }
        if (in.templateId() != null && templates.find(in.templateId()).isEmpty()) throw new DomainException(ErrorCode.VALIDATION);
        List<RequiredItem> required = completion.requiredLiveItems(courseId, clock.now());
        // approval reads the gradebook's official grade (spec front E §10): it is enough that something counts toward it, required or not
        boolean graded = gradebook.hasGradedItems(courseId, clock.now());
        if (in.approval() && !graded) throw new DomainException(ErrorCode.CERTIFICATE_NO_GRADED_ITEMS);
        CertificateConfig config = new CertificateConfig(courseId, in.participation(), in.approval(), in.minAttendancePercent(),
                in.minGradePercent(), in.requireEndorsement());
        configs.save(config, in.templateId(), me);
        return view(config, in.templateId(), required, true, graded);
    }

    /**
     * Function: myStatus
     *
     * 404 if the course does not exist or the asker is not a student of the course (with any enrolment status).
     */
    @Transactional(readOnly = true)
    public MyCertificate myStatus(UUID courseId) {
        courses.require(courseId);
        UUID me = currentUser();
        if (!enrollments.isStudentAnyState(me, courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
        CertificateConfig config = config(courseId);
        if (!config.enabled()) return new Disabled(false);
        ParticipantStatus s = evaluator.evaluate(config, List.of(me), clock.now()).get(me);
        GradeView grade = s.grade() == null ? null
                : new GradeView(s.grade().percent(), config.minGradePercent(), s.grade().ungraded(), s.grade().awaitingSubmission());
        Map<CertificateType, IssuedRef> mine = issued.latestByUser(courseId, List.of(me)).getOrDefault(me, Map.of());
        return new MyCertificateStatus(true, s.participation(), s.approval(), s.requiredDone(), s.requiredTotal(),
                s.pending().stream().map(i -> new PendingItem(i.itemId(), i.title())).toList(),
                new AttendanceView(s.attendance().held(), s.attendance().attended(), s.attendance().percent(), config.minAttendancePercent()),
                grade, config.requireEndorsement(), s.endorsed(), mine.get(CertificateType.PARTICIPATION),
                mine.get(CertificateType.APPROVAL));
    }

    /**
     * Function: participants
     *
     * Students of the course with any enrolment status that the viewer can see, with their status, ordered by name.
     * {@code group}: absent = all, {@code none} = no parallel, or the id of a parallel; {@code state}: absent or {@code all} = all,
     * otherwise, those who have either of the two types in that state (any other value ⇒ 422). A fixed number of queries, not one per student.
     */
    @Transactional(readOnly = true)
    public ParticipantsView participants(UUID courseId, String group, String state) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        requireIssue(me, course);
        UUID groupFilter = CourseGroups.parseGroup(group);
        Outcome stateFilter = parseState(state);
        Instant now = clock.now();

        boolean restricted = groups.isRestricted(me, courseId);
        Map<UUID, String> enrolment = enrollments.studentEnrolmentStates(courseId, now);
        Set<UUID> visible = restricted ? groups.visibleStudents(me, courseId, enrolment.keySet()) : enrolment.keySet();
        Map<UUID, List<GroupRef>> groupsOf = groups.groupsByUser(courseId, visible);
        List<UUID> asked = visible.stream().filter(u -> inGroup(groupsOf.getOrDefault(u, List.of()), groupFilter)).toList();
        if (asked.isEmpty()) return new ParticipantsView(restricted, List.of());

        Map<UUID, ParticipantStatus> statuses = evaluator.evaluate(config(courseId), asked, now);
        List<ParticipantStatus> shown = statuses.values().stream()
                .filter(s -> stateFilter == null || s.participation() == stateFilter || s.approval() == stateFilter).toList();
        Map<UUID, Endorsement> endorsedBy = endorsements.endorsements(courseId);
        Set<UUID> people = new HashSet<>();
        for (ParticipantStatus s : shown) {
            people.add(s.userId());
            Endorsement e = endorsedBy.get(s.userId());
            if (e != null && e.endorsedBy() != null) people.add(e.endorsedBy());
        }
        Map<UUID, UserAccount> account = accounts.findAllById(people).stream().collect(Collectors.toMap(UserAccount::id, Function.identity()));

        Map<UUID, Map<CertificateType, IssuedRef>> certificateOf = issued.latestByUser(courseId, asked);
        List<ParticipantRow> rows = new ArrayList<>(shown.size());
        for (ParticipantStatus s : shown) {
            UserAccount a = account.get(s.userId());
            Endorsement e = s.endorsed() ? endorsedBy.get(s.userId()) : null;
            UserAccount by = e == null || e.endorsedBy() == null ? null : account.get(e.endorsedBy());
            GradeSummary grade = s.grade() == null ? null
                    : new GradeSummary(s.grade().percent(), s.grade().ungraded(), s.grade().awaitingSubmission());
            Map<CertificateType, IssuedRef> certificates = certificateOf.getOrDefault(s.userId(), Map.of());
            rows.add(new ParticipantRow(s.userId(), a == null ? null : name(a), a == null ? null : a.username(),
                    groupsOf.getOrDefault(s.userId(), List.of()), enrolment.get(s.userId()), s.requiredDone(), s.requiredTotal(),
                    new AttendanceSummary(s.attendance().held(), s.attendance().attended(), s.attendance().percent()), grade, s.endorsed(),
                    by == null ? null : name(by), e == null ? null : e.endorsedAt(), s.participation(), s.approval(),
                    certificates.get(CertificateType.PARTICIPATION), certificates.get(CertificateType.APPROVAL)));
        }
        Collator collator = Collator.getInstance(Locale.forLanguageTag("es"));
        rows.sort(Comparator.comparing((ParticipantRow r) -> Objects.toString(r.displayName(), ""), collator)
                .thenComparing(r -> Objects.toString(r.username(), "")));
        return new ParticipantsView(restricted, rows);
    }

    /**
     * Function: endorse
     *
     * Gives or withdraws the endorsement for these students; returns for how many it changed. All or nothing: if any is not a student of
     * the course or the caller does not see them, 404 without touching anyone; if the course requires the endorsement and any already has
     * a valid certificate of the course, withdrawing it is 409 {@code CERTIFICATE_ENDORSEMENT_LOCKED} (spec §4.2, point 3), also without
     * touching anyone. It does not look at the closed period (spec §10). Giving it queues those people for automatic issuance; withdrawing
     * it does not.
     */
    @Transactional
    public int endorse(UUID courseId, Collection<UUID> userIds, boolean endorsed) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        requireIssue(me, course);
        Set<UUID> asked = new LinkedHashSet<>(userIds);
        if (!new HashSet<>(enrollments.studentIdsAnyState(courseId)).containsAll(asked)) throw new DomainException(ErrorCode.NOT_FOUND);
        if (groups.isRestricted(me, courseId) && !groups.visibleStudents(me, courseId, asked).containsAll(asked)) {
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
        if (!endorsed && config(courseId).requireEndorsement() && issued.anyValid(courseId, asked)) {
            throw new DomainException(ErrorCode.CERTIFICATE_ENDORSEMENT_LOCKED);
        }
        if (!endorsed) return endorsements.retract(courseId, asked);
        int changed = endorsements.endorse(courseId, asked, me);
        triggers.endorsed(courseId, asked);   // receiving the endorsement is an act on the person (spec §4.6)
        return changed;
    }

    private void requireIssue(UUID me, CourseView course) {
        if (!permissions.has(me, Capabilities.CERTIFICATE_ISSUE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    private static Outcome parseState(String state) {
        if (state == null || state.isBlank() || "all".equals(state)) return null;
        Outcome o = STATE_FILTERS.get(state);
        if (o == null) throw new DomainException(ErrorCode.VALIDATION);
        return o;
    }

    private static boolean inGroup(List<GroupRef> mine, UUID filter) {
        if (filter == null) return true;
        if (CourseGroups.NO_GROUP.equals(filter)) return mine.isEmpty();
        return mine.stream().anyMatch(g -> g.id().equals(filter));
    }

    private static String name(UserAccount a) { return a.displayName() == null || a.displayName().isBlank() ? a.username() : a.displayName(); }

    private CertificateConfig config(UUID courseId) {
        return configs.find(courseId).orElseGet(() -> CertificateConfig.disabled(courseId));
    }

    private UUID templateOf(UUID courseId) { return templates.courseTemplateId(courseId).orElse(null); }

    private static CertificateSettings view(CertificateConfig c, UUID templateId, List<RequiredItem> required, boolean canConfigure,
                                            boolean gradedItems) {
        int gradable = (int) required.stream().filter(i -> i.kind().isGradable()).count();
        return new CertificateSettings(c.participation(), c.approval(), c.minAttendancePercent(), c.minGradePercent(),
                c.requireEndorsement(), required.size(), gradable, canConfigure, templateId, gradedItems);
    }

    private static boolean percent(int value) { return value >= 1 && value <= 100; }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
