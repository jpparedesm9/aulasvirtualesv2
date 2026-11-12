package cloud.aulasvirtuales.lms.userimport.internal;

import cloud.aulasvirtuales.lms.identity.UserSlotGuard;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.userimport.internal.RowValidator.Outcome;
import cloud.aulasvirtuales.lms.userimport.internal.RowValidator.RowCheck;
import cloud.aulasvirtuales.lms.userimport.internal.UserCsv.ParsedFile;
import cloud.aulasvirtuales.lms.userimport.internal.UserCsv.ParsedRow;
import cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportJob;
import cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportRow;
import cloud.aulasvirtuales.lms.userimport.internal.repo.UserImportJobRepository;
import cloud.aulasvirtuales.lms.userimport.internal.repo.UserImportRowRepository;
import cloud.aulasvirtuales.lms.userimport.internal.repo.WelcomeQueueRepository;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Carga masiva de usuarios: la vista previa (síncrona, sin escribir nada) y el lanzamiento del trabajo, los dos con el validador único
 * {@link RowValidator}; la consulta de los trabajos y su informe. El trabajo lo procesa {@link UserImportJobs} en segundo plano.
 */
@Service
public class UserImportService {

    /**
     * Un trabajo de carga. Los contadores de personas y filas los lleva el trabajo; los de bienvenidas salen de la cola por
     * {@code job_id}: {@code welcomesQueued} todas las que la carga puso en la cola, {@code welcomesDelivered} las entregadas al servicio
     * de correo y {@code welcomesFailed} las que agotaron sus intentos. {@code error} es una clave ({@code import.problem.<clave>}).
     */
    public record JobDto(UUID id, UserImportJob.Status status, boolean sendWelcome, int totalRows, int totalPeople, int processedPeople,
                         int createdCount, int existingCount, int errorRows, int welcomesQueued, int welcomesDelivered,
                         int welcomesFailed, UUID createdBy, Instant createdAt, Instant startedAt, Instant finishedAt, String error) { }

    /** El informe ya escrito y el nombre con el que se descarga. */
    public record Report(String filename, byte[] content) { }

    // claves del payload de una fila: las celdas del archivo tal como venían (sin las vacías)
    static final String EMAIL = "email";
    private static final String NAME = "name";
    private static final String USERNAME = "username";
    private static final String ROLE = "role";
    private static final String COHORT = "cohort";
    private static final String COURSE = "course";
    private static final String COURSE_ROLE = "courseRole";
    private static final String GROUP = "group";
    private static final String LOCALE = "locale";
    private static final String NATIONAL_ID = "nationalId";
    private static final int FLUSH_EVERY = 500;

    /** Una fila de la vista previa; {@code problems} y {@code notes} son claves ({@code userImport.problems.<clave>} en la interfaz). */
    public record PreviewRow(int line, String email, String username, Outcome outcome, List<String> problems, List<String> notes) { }

    /**
     * {@code newAccounts}/{@code existingAccounts}: personas con al menos una fila sin error (las que la carga creará o usará);
     * {@code assignments}: cohortes y matrículas de las filas sin error; {@code freeSeats}: cupos libres del plan ahora mismo
     * ({@code null} = sin tope); {@code fits}: las cuentas nuevas caben en esos cupos.
     */
    public record Summary(int newAccounts, int existingAccounts, int assignments, int errorRows, Integer freeSeats, boolean fits) { }

    public record Preview(List<PreviewRow> rows, Summary summary) { }

    private final RowValidator validator;
    private final ObjectProvider<UserSlotGuard> slots;
    private final UserImportJobRepository jobs;
    private final UserImportRowRepository rows;
    private final WelcomeQueueRepository welcomes;
    private final ImportReport reports;
    private final UserImportProperties props;
    private final EntityManager em;

    public UserImportService(RowValidator validator, ObjectProvider<UserSlotGuard> slots, UserImportJobRepository jobs,
                             UserImportRowRepository rows, WelcomeQueueRepository welcomes, ImportReport reports, UserImportProperties props,
                             EntityManager em) {
        this.validator = validator;
        this.slots = slots;
        this.jobs = jobs;
        this.rows = rows;
        this.welcomes = welcomes;
        this.reports = reports;
        this.props = props;
        this.em = em;
    }

    /** Lee y valida el archivo en una sola transacción de lectura; {@code IMPORT_FILE_INVALID} si no se puede leer. */
    @Transactional(readOnly = true)
    public Preview preview(byte[] csv) {
        ParsedFile file = UserCsv.parse(csv);
        List<RowCheck> checks = validator.validate(file.rows());
        Map<Integer, String> emailByLine = new HashMap<>();
        for (ParsedRow r : file.rows()) emailByLine.put(r.line(), r.email());
        List<PreviewRow> rows = checks.stream()
                .map(c -> new PreviewRow(c.line(), emailByLine.get(c.line()), c.username(), c.outcome(), c.problems(), c.notes())).toList();
        return new Preview(rows, summarize(checks));
    }

    /**
     * Lanza la carga: lee y valida el archivo como la vista previa y guarda el trabajo ({@code PENDING}) con una fila por línea; las
     * filas con error quedan ya cerradas con sus motivos. El archivo no se guarda. {@code IMPORT_BUSY} si ya hay un trabajo activo,
     * {@code IMPORT_FILE_INVALID} si no se puede leer o ninguna fila es válida, {@code IMPORT_EXCEEDS_PLAN} si las cuentas nuevas no
     * caben en los cupos libres del plan.
     */
    @Transactional
    public JobDto launch(byte[] csv, boolean sendWelcome) {
        ParsedFile file = UserCsv.parse(csv);
        if (!jobs.findActive().isEmpty()) throw new DomainException(ErrorCode.IMPORT_BUSY);
        List<RowCheck> checks = validator.validate(file.rows());
        Summary summary = summarize(checks);
        int people = summary.newAccounts() + summary.existingAccounts();
        if (people == 0) {
            throw new DomainException(ErrorCode.IMPORT_FILE_INVALID, new DefaultMessageSourceResolvable(new String[]{"import.file.no-valid-rows"},
                    "no-valid-rows")).withProperty("reason", "no-valid-rows");
        }
        if (!summary.fits()) {
            throw new DomainException(ErrorCode.IMPORT_EXCEEDS_PLAN, summary.newAccounts(), summary.freeSeats())
                    .withProperty("newAccounts", summary.newAccounts()).withProperty("freeSeats", summary.freeSeats());
        }
        AuthenticatedPrincipal actor = AuthenticatedPrincipal.current();
        UserImportJob job = new UserImportJob(sendWelcome, actor.userId(), actor.locale() == null ? "es" : actor.locale(),
                file.rows().size(), people);
        job.addCounts(0, 0, 0, summary.errorRows());
        try {
            job = jobs.saveAndFlush(job);
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.IMPORT_BUSY);   // otro lanzamiento simultáneo ganó el índice de un trabajo activo
        }
        JobDto dto = toDto(job, Map.of());
        Map<Integer, RowCheck> byLine = new HashMap<>();
        for (RowCheck c : checks) byLine.put(c.line(), c);
        int n = 0;
        for (ParsedRow r : file.rows()) {
            RowCheck c = byLine.get(r.line());
            UserImportRow row = new UserImportRow(job.getId(), r.line(), c.emailKey() == null ? "" : c.emailKey(), payload(r));
            if (c.outcome() == Outcome.ERROR) row.resolve(UserImportRow.Outcome.ERROR, keys(c.problems()), keys(c.notes()), null, null);
            em.persist(row);
            if (++n % FLUSH_EVERY == 0) {
                em.flush();
                em.clear();
            }
        }
        return dto;
    }

    /** Los trabajos de la ventana de retención (y el activo), más recientes primero. */
    @Transactional(readOnly = true)
    public List<JobDto> list() {
        return jobs.recent(Instant.now().minus(props.retention())).stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public JobDto get(UUID id) {
        return toDto(require(id));
    }

    /** El informe por fila en el idioma de quien lanzó la carga (decisión 15). */
    @Transactional(readOnly = true)
    public Report report(UUID id) {
        UserImportJob job = require(id);
        Locale locale = Locale.forLanguageTag(job.getCreatedByLocale() == null ? "es" : job.getCreatedByLocale());
        LocalDate date = LocalDate.ofInstant(job.getCreatedAt(), ZoneOffset.UTC);
        return new Report(reports.filename(date, locale), reports.write(rows.findByJobIdOrderByLine(id), locale));
    }

    private UserImportJob require(UUID id) {
        return jobs.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    private JobDto toDto(UserImportJob job) {
        Map<String, Integer> welcomesByStatus = new HashMap<>();
        for (Object[] r : welcomes.countByStatusOfJob(job.getId())) welcomesByStatus.put((String) r[0], ((Number) r[1]).intValue());
        return toDto(job, welcomesByStatus);
    }

    private static JobDto toDto(UserImportJob j, Map<String, Integer> welcomesByStatus) {
        int queued = welcomesByStatus.values().stream().mapToInt(Integer::intValue).sum();
        return new JobDto(j.getId(), j.getStatus(), j.isSendWelcome(), j.getTotalRows(), j.getTotalPeople(), j.getProcessedPeople(),
                j.getCreatedCount(), j.getExistingCount(), j.getErrorRows(), queued, welcomesByStatus.getOrDefault("DELIVERED", 0),
                welcomesByStatus.getOrDefault("FAILED", 0), j.getCreatedBy(), j.getCreatedAt(), j.getStartedAt(), j.getFinishedAt(), j.getError());
    }

    /** Las claves de problemas o notas tal como se guardan en una fila (nulo si no hay ninguna). */
    static String keys(List<String> keys) {
        return keys.isEmpty() ? null : String.join(ImportReport.KEY_SEPARATOR, keys);
    }

    private static Map<String, Object> payload(ParsedRow r) {
        Map<String, Object> p = new HashMap<>();
        put(p, EMAIL, r.email());
        put(p, NAME, r.name());
        put(p, USERNAME, r.username());
        put(p, ROLE, r.role());
        put(p, COHORT, r.cohort());
        put(p, COURSE, r.course());
        put(p, COURSE_ROLE, r.courseRole());
        put(p, GROUP, r.group());
        put(p, LOCALE, r.locale());
        put(p, NATIONAL_ID, r.nationalId());
        return p;
    }

    private static void put(Map<String, Object> p, String key, String value) {
        if (value != null) p.put(key, value);
    }

    /** La fila del archivo tal como se leyó, para volver a validarla al procesarla. */
    static ParsedRow parsed(UserImportRow row) {
        Map<String, Object> p = row.getPayload();
        return new ParsedRow(row.getLine(), str(p, EMAIL), str(p, NAME), str(p, USERNAME), str(p, ROLE), str(p, COHORT), str(p, COURSE),
                str(p, COURSE_ROLE), str(p, GROUP), str(p, LOCALE), str(p, NATIONAL_ID), null);
    }

    private static String str(Map<String, Object> p, String key) {
        Object v = p.get(key);
        return v == null ? null : v.toString();
    }

    private Summary summarize(List<RowCheck> checks) {
        Set<String> created = new HashSet<>();
        Set<String> existing = new HashSet<>();
        int assignments = 0;
        int errorRows = 0;
        for (RowCheck c : checks) {
            switch (c.outcome()) {
                case ERROR -> errorRows++;
                case CREATE -> created.add(c.emailKey());
                case EXISTING -> existing.add(c.emailKey());
            }
            if (c.plan() != null) {
                if (c.plan().cohortId() != null) assignments++;
                if (c.plan().courseId() != null) assignments++;
            }
        }
        UserSlotGuard guard = slots.getIfAvailable();
        OptionalInt free = guard == null ? OptionalInt.empty() : guard.freeSeats();
        Integer freeSeats = free.isPresent() ? free.getAsInt() : null;
        return new Summary(created.size(), existing.size(), assignments, errorRows, freeSeats, freeSeats == null || created.size() <= freeSeats);
    }
}
