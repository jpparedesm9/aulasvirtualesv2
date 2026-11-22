package cloud.aulasvirtuales.lms.catalog.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.PeriodRef;
import cloud.aulasvirtuales.lms.catalog.Periods;
import cloud.aulasvirtuales.lms.catalog.internal.domain.AcademicPeriod;
import cloud.aulasvirtuales.lms.catalog.internal.repo.AcademicPeriodRepository;
import cloud.aulasvirtuales.lms.catalog.internal.repo.CourseRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: PeriodService
 *
 * Periodos académicos de la institución: crear, editar, cambiar de estado y borrar. Implementa {@link Periods} para los demás módulos.
 *
 * El estado del periodo decide si sus cursos son de solo lectura: con el periodo CLOSED, {@code CatalogService} rechaza las escrituras
 * del curso. Crear, editar, cambiar de estado y borrar exige {@code period:manage}.
 */
@Service
@Transactional
public class PeriodService implements Periods {

    private final AcademicPeriodRepository periods;
    private final CourseRepository courses;
    private final Permissions permissions;

    public PeriodService(AcademicPeriodRepository periods, CourseRepository courses, Permissions permissions) {
        this.periods = periods;
        this.courses = courses;
        this.permissions = permissions;
    }

    /** Todos los periodos, del inicio más reciente al más antiguo (sin fecha al final) y por nombre. Exige {@code course:browse}. */
    @Transactional(readOnly = true)
    public List<AcademicPeriod> list() {
        if (!permissions.has(userId(), Capabilities.COURSE_BROWSE, permissions.systemNodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return periods.findAll().stream()
                .sorted(Comparator.comparing(AcademicPeriod::getStartsOn, Comparator.nullsLast(Comparator.<LocalDate>reverseOrder()))
                        .thenComparing(p -> p.getName().toLowerCase()))
                .toList();
    }

    /** ¿Puede la persona autenticada administrar periodos? (decide si ve el número de cursos). */
    @Transactional(readOnly = true)
    public boolean canManage() { return permissions.has(userId(), Capabilities.PERIOD_MANAGE); }

    @Transactional(readOnly = true)
    public long courseCount(UUID periodId) { return courses.countByPeriodId(periodId); }

    /**
     * Function: create
     *
     * Crea un periodo en estado PLANNED. Exige {@code period:manage}.
     *
     * Throws:
     *
     *    DomainException con {@code PERIOD_NAME_TAKEN} si el nombre ya existe (sin distinguir mayúsculas) o {@code VALIDATION} si el fin es
     *    anterior al inicio.
     */
    public AcademicPeriod create(String name, String code, LocalDate startsOn, LocalDate endsOn) {
        requireManage();
        String clean = name.trim();
        if (periods.existsByNameIgnoreCase(clean)) throw new DomainException(ErrorCode.PERIOD_NAME_TAKEN);
        validateDates(startsOn, endsOn);
        AcademicPeriod p = new AcademicPeriod(UUID.randomUUID(), clean);
        p.setCode(blankToNull(code));
        p.setDates(startsOn, endsOn);
        return periods.saveAndFlush(p);
    }

    /** Campos nulos = sin cambio; {@code clearDates} borra ambas fechas. */
    public AcademicPeriod update(UUID id, String name, String code, LocalDate startsOn, LocalDate endsOn, Boolean clearDates) {
        requireManage();
        AcademicPeriod p = get(id);
        if (name != null) {
            String clean = name.trim();
            if (clean.isEmpty()) throw new DomainException(ErrorCode.VALIDATION);
            if (!clean.equalsIgnoreCase(p.getName()) && periods.existsByNameIgnoreCase(clean)) throw new DomainException(ErrorCode.PERIOD_NAME_TAKEN);
            p.setName(clean);
        }
        if (code != null) p.setCode(blankToNull(code));
        LocalDate start = p.getStartsOn();
        LocalDate end = p.getEndsOn();
        if (Boolean.TRUE.equals(clearDates)) { start = null; end = null; }
        else {
            if (startsOn != null) start = startsOn;
            if (endsOn != null) end = endsOn;
        }
        validateDates(start, end);
        p.setDates(start, end);
        return periods.saveAndFlush(p);
    }

    /**
     * Function: changeStatus
     *
     * Cambia el estado (PLANNED, ACTIVE o CLOSED). Cualquier paso entre los tres estados es válido; cerrar el periodo pone sus cursos en
     * solo lectura y reabrirlo los vuelve a abrir.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} si el estado no existe.
     */
    public AcademicPeriod changeStatus(UUID id, String status) {
        requireManage();
        AcademicPeriod p = get(id);
        p.setStatus(parseStatus(status));
        return periods.saveAndFlush(p);
    }

    /**
     * Function: delete
     *
     * Borra el periodo. Exige {@code period:manage}.
     *
     * Throws:
     *
     *    DomainException con {@code PERIOD_IN_USE} si algún curso lo usa.
     */
    public void delete(UUID id) {
        requireManage();
        AcademicPeriod p = get(id);
        if (courses.countByPeriodId(id) > 0) throw new DomainException(ErrorCode.PERIOD_IN_USE);
        periods.delete(p);
        periods.flush();
    }

    // --- API pública (Periods): sin permisos, quien llama los comprueba ---

    @Override
    @Transactional(readOnly = true)
    public Optional<PeriodRef> find(UUID id) { return periods.findById(id).map(PeriodService::ref); }

    @Override
    @Transactional(readOnly = true)
    public PeriodRef require(UUID id) { return find(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)); }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, String> names(Collection<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        return periods.findAllById(ids).stream().collect(Collectors.toMap(AcademicPeriod::getId, AcademicPeriod::getName));
    }

    private static PeriodRef ref(AcademicPeriod p) { return new PeriodRef(p.getId(), p.getName(), p.getStatus().name()); }

    private AcademicPeriod get(UUID id) { return periods.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)); }

    private void requireManage() {
        if (!permissions.has(userId(), Capabilities.PERIOD_MANAGE)) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }

    private static AcademicPeriod.Status parseStatus(String status) {
        try {
            return AcademicPeriod.Status.valueOf(status);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }

    private static void validateDates(LocalDate start, LocalDate end) {
        if (start != null && end != null && end.isBefore(start)) throw new DomainException(ErrorCode.VALIDATION);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
