package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.Periods;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.Cohort;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.CohortMember;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.CohortMemberRepository;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.CohortRepository;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: CohortService
 *
 * Cohortes: grupos de usuarios de la institución que alimentan matrículas sincronizadas (método COHORT). Ver y listar exige
 * {@code cohort:view}; crear, editar, borrar y cambiar miembros exige {@code cohort:manage} (permisos de institución, sin curso).
 */
@Service
@Transactional
public class CohortService {

    public record Member(UserAccount user, java.time.Instant addedAt) { }
    public record AddResult(List<UUID> added, List<UUID> alreadyMembers, List<String> unknownLogins) { }

    private final CohortRepository cohorts;
    private final CohortMemberRepository members;
    private final EnrollmentService enrollment;
    private final UserAccounts accounts;
    private final Permissions permissions;
    private final Periods periods;

    public CohortService(CohortRepository cohorts, CohortMemberRepository members, EnrollmentService enrollment,
                         UserAccounts accounts, Permissions permissions, Periods periods) {
        this.cohorts = cohorts;
        this.members = members;
        this.enrollment = enrollment;
        this.accounts = accounts;
        this.permissions = permissions;
        this.periods = periods;
    }

    @Transactional(readOnly = true)
    public List<Cohort> list() {
        require(Capabilities.COHORT_VIEW);
        return cohorts.findAllByOrderByNameAsc();
    }

    @Transactional(readOnly = true)
    public long memberCount(UUID cohortId) { return members.countByCohortId(cohortId); }

    @Transactional(readOnly = true)
    public Cohort get(UUID id) {
        require(Capabilities.COHORT_VIEW);
        return find(id);
    }

    public Cohort create(String name, String idNumber, String description, UUID periodId) {
        require(Capabilities.COHORT_MANAGE);
        String number = blankToNull(idNumber);
        if (number != null && cohorts.existsByIdNumber(number)) throw new DomainException(ErrorCode.CONFLICT);
        if (periodId != null) periods.require(periodId);
        Cohort c = new Cohort(name.trim(), number, description);
        c.setPeriodId(periodId);
        return cohorts.saveAndFlush(c);
    }

    /**
     * Function: update
     *
     * Edita una cohorte. Campos nulos = sin cambio. {@code clearPeriod} quita el periodo (y gana sobre {@code periodId}). El periodo es
     * informativo: vale en cualquier estado.
     *
     * Throws:
     *
     *    DomainException con {@code CONFLICT} si el nuevo {@code id_number} ya lo usa otra cohorte.
     */
    public Cohort update(UUID id, String name, String idNumber, String description, UUID periodId, boolean clearPeriod) {
        require(Capabilities.COHORT_MANAGE);
        Cohort c = find(id);
        if (name != null) c.setName(name.trim());
        if (idNumber != null) {
            String number = blankToNull(idNumber);
            if (number != null && !number.equals(c.getIdNumber()) && cohorts.existsByIdNumber(number)) throw new DomainException(ErrorCode.CONFLICT);
            c.setIdNumber(number);
        }
        if (description != null) c.setDescription(description);
        if (clearPeriod) {
            c.setPeriodId(null);
        } else if (periodId != null && !periodId.equals(c.getPeriodId())) {
            periods.require(periodId);
            c.setPeriodId(periodId);
        }
        return cohorts.saveAndFlush(c);
    }

    /**
     * Function: delete
     *
     * Borra la cohorte y, con ella, los métodos de matrícula que la usan (retirando los roles que concedían). Se rechaza si alguno de los
     * cursos conectados es de solo lectura ({@link EnrollmentService#requireCohortCoursesWritable}).
     */
    public void delete(UUID id) {
        require(Capabilities.COHORT_MANAGE);
        Cohort c = find(id);
        enrollment.requireCohortCoursesWritable(id);
        enrollment.removeMethodsOfCohort(id);
        cohorts.delete(c);
        cohorts.flush();
    }

    @Transactional(readOnly = true)
    public List<Member> members(UUID cohortId) {
        require(Capabilities.COHORT_VIEW);
        find(cohortId);
        List<CohortMember> rows = members.findByCohortId(cohortId);
        Map<UUID, UserAccount> users = accounts.findAllById(rows.stream().map(CohortMember::getUserId).toList()).stream()
                .collect(Collectors.toMap(UserAccount::id, u -> u));
        return rows.stream().filter(r -> users.containsKey(r.getUserId())).map(r -> new Member(users.get(r.getUserId()), r.getAddedAt()))
                .sorted(Comparator.comparing((Member m) -> m.user().displayName().toLowerCase())).toList();
    }

    /**
     * Function: addMembers
     *
     * Añade miembros por id y por login (los logins desconocidos se devuelven en {@code unknownLogins} sin fallar). Quien ya es miembro
     * no se duplica. Tras escribir, dispara la matrícula en cada curso conectado ({@code EnrollmentService.onMemberAdded}).
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si algún id de usuario no existe.
     */
    public AddResult addMembers(UUID cohortId, Collection<UUID> userIds, Collection<String> logins) {
        require(Capabilities.COHORT_MANAGE);
        find(cohortId);
        Set<UUID> wanted = new LinkedHashSet<>(userIds == null ? List.of() : userIds);
        List<String> unknown = new ArrayList<>();
        if (logins != null) {
            for (String login : logins) {
                if (login == null || login.isBlank()) continue;
                accounts.findByLogin(login).ifPresentOrElse(u -> wanted.add(u.id()), () -> unknown.add(login));
            }
        }
        Set<UUID> existingUsers = accounts.findAllById(wanted).stream().map(UserAccount::id).collect(Collectors.toSet());
        List<UUID> added = new ArrayList<>();
        List<UUID> already = new ArrayList<>();
        for (UUID uid : wanted) {
            if (!existingUsers.contains(uid)) throw new DomainException(ErrorCode.NOT_FOUND);
            if (members.findByCohortIdAndUserId(cohortId, uid).isPresent()) { already.add(uid); continue; }
            members.save(new CohortMember(cohortId, uid));
            added.add(uid);
        }
        members.flush();
        for (UUID uid : added) enrollment.onMemberAdded(cohortId, uid);
        return new AddResult(added, already, unknown);
    }

    /**
     * Function: removeMember
     *
     * Quita a la persona de la cohorte y aplica la acción de retirada de cada método conectado ({@code EnrollmentService.onMemberRemoved}).
     */
    public void removeMember(UUID cohortId, UUID userId) {
        require(Capabilities.COHORT_MANAGE);
        find(cohortId);
        CohortMember m = members.findByCohortIdAndUserId(cohortId, userId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        members.delete(m);
        members.flush();
        enrollment.onMemberRemoved(cohortId, userId);
    }

    private Cohort find(UUID id) { return cohorts.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)); }

    private void require(String capability) {
        if (!permissions.has(AuthenticatedPrincipal.current().userId(), capability)) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
