package cloud.aulasvirtuales.lms.userimport.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.enrollment.Roster;
import cloud.aulasvirtuales.lms.identity.NewUserWithoutPassword;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.userimport.internal.RowValidator.Plan;
import cloud.aulasvirtuales.lms.userimport.internal.RowValidator.RowCheck;
import cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportJob;
import cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportRow;
import cloud.aulasvirtuales.lms.userimport.internal.repo.UserImportJobRepository;
import cloud.aulasvirtuales.lms.userimport.internal.repo.UserImportRowRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * El trabajo de carga masiva en segundo plano, para la institución del contexto. Cada pasada toma el trabajo activo y procesa como
 * mucho {@code people-per-tick} personas, en el orden de su primera fila, actuando como quien lo lanzó (sus permisos vivos, decisión
 * 9). Por persona, cada paso en su propia transacción corta (REQUIRES_NEW), con el trabajo bloqueado para que los contadores no se
 * pisen y las filas reclamadas con {@code SKIP LOCKED}:
 * <ol>
 *   <li>volver a validar a la persona con {@link RowValidator} (lo que cambió desde el lanzamiento se detecta: sus filas quedan con
 *       error);</li>
 *   <li>la cuenta: si existe, se usa; si no, se crea sin contraseña con su rol (aditivo) y, si se pidió, su bienvenida en la cola;</li>
 *   <li>por fila, la cohorte y la matrícula con paralelo por {@link Roster}, con las puertas de siempre.</li>
 * </ol>
 * Una {@link DomainException} de un paso deshace solo ese paso; el fallo se anota en otra transacción corta y la carga sigue. Ninguna
 * transacción abarca a dos personas.
 */
@Component
public class UserImportJobs {
    private static final Logger log = LoggerFactory.getLogger(UserImportJobs.class);

    /** Sin cupos en el plan al crear la cuenta (otro administrador los ocupó a mitad de la carga, decisión 10). */
    public static final String NO_SEATS = "no-seats";
    /** El correo o el usuario los tomó otra cuenta entre la validación y el alta. */
    public static final String ACCOUNT_CONFLICT = "account-conflict";
    /** Quien lanzó la carga ya no tiene {@code users:manage} para crear la cuenta. */
    public static final String USERS_FORBIDDEN = "users-forbidden";
    /** La persona está en otro paralelo puesto por un método de matrícula. */
    public static final String GROUP_PROTECTED = "group-protected";
    /** La cuenta de quien lanzó la carga se borró o ya no está activa (p. ej. suspendida): el trabajo termina en FAILED. */
    public static final String LAUNCHER_GONE = "launcher-gone";
    public static final String UNEXPECTED_ERROR = "unexpected-error";

    /** Los motivos que solo aparecen al procesar (los de la validación están en {@link RowValidator#PROBLEMS}). */
    public static final List<String> PROBLEMS = List.of(NO_SEATS, ACCOUNT_CONFLICT, USERS_FORBIDDEN, GROUP_PROTECTED, LAUNCHER_GONE,
            UNEXPECTED_ERROR);

    private static final String COHORT_STAGE = "cohort";
    private static final String COURSE_STAGE = "course";

    private final UserImportJobRepository jobs;
    private final UserImportRowRepository rows;
    private final RowValidator validator;
    private final UserAccounts accounts;
    private final Permissions permissions;
    private final Roster roster;
    private final WelcomeQueue welcomeQueue;
    private final UserImportProperties props;
    private final TransactionTemplate step;
    /** Gancho de las pruebas: corre entre la revalidación de una persona y su cuenta (para intercalar dos pasadas). */
    private volatile Runnable afterRevalidation = () -> { };

    UserImportJobs(UserImportJobRepository jobs, UserImportRowRepository rows, RowValidator validator, UserAccounts accounts,
                   Permissions permissions, Roster roster, WelcomeQueue welcomeQueue, UserImportProperties props,
                   PlatformTransactionManager txManager) {
        this.jobs = jobs;
        this.rows = rows;
        this.validator = validator;
        this.accounts = accounts;
        this.permissions = permissions;
        this.roster = roster;
        this.welcomeQueue = welcomeQueue;
        this.props = props;
        this.step = new TransactionTemplate(txManager);
        this.step.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Quién lanzó el trabajo y qué pidió. */
    private record Launch(UUID jobId, UUID launcher, String locale, boolean sendWelcome) { }

    /** La cuenta de una persona: creada por la carga o existente. */
    private record Account(UUID userId, String username, UserImportRow.Outcome outcome) { }

    /** Una fila que pasó la revalidación: lo que hay que aplicarle y las notas que lleva. */
    private record Pending(UUID rowId, int line, Plan plan, String note) { }

    /** Lo que la revalidación deja de una persona: la cuenta que habría que crear o usar y sus filas pendientes. */
    private record Person(String emailKey, RowValidator.Outcome outcome, String username, Plan account, List<Pending> rows) { }

    /**
     * Una pasada del trabajo activo de la institución del contexto. Lo pasa a RUNNING; sin quien lo lanzó, termina en FAILED. Cuando no
     * le quedan filas pendientes, COMPLETED.
     *
     * @return cuántas personas trató
     */
    public int process() {
        Launch launch = step.execute(s -> start());
        if (launch == null) return 0;
        AuthenticatedPrincipal launcher = new AuthenticatedPrincipal(launch.launcher(), TenantContext.require(),
                AuthenticatedPrincipal.Kind.USER, launch.locale());
        int handled = asUser(launcher, () -> {
            List<String> people = step.execute(s -> rows.nextPeople(launch.jobId(), props.peoplePerTick()));
            for (String emailKey : people) processPerson(launch, emailKey);
            return people.size();
        });
        step.executeWithoutResult(s -> finishIfDone(launch.jobId()));
        return handled;
    }

    /** Borra los trabajos terminados de más de {@code retention} (sus filas en cascada); los activos nunca. Devuelve cuántos borró. */
    public int cleanup() {
        Instant cutoff = Instant.now().minus(props.retention());
        return step.execute(s -> jobs.deleteFinishedBefore(cutoff));
    }

    private Launch start() {
        UserImportJob job = jobs.lockActive().orElse(null);
        if (job == null) return null;
        // sin cuenta (se borró) o con la cuenta ya no activa (suspendida): nadie actúa en su nombre
        boolean launcherActive = job.getCreatedBy() != null && accounts.findById(job.getCreatedBy())
                .filter(a -> a.status() == UserAccount.UserStatusView.ACTIVE).isPresent();
        if (!launcherActive) {
            job.addCounts(0, 0, 0, rows.failPending(job.getId(), LAUNCHER_GONE));
            job.markFailed(LAUNCHER_GONE);
            log.warn("Carga masiva {} detenida: la cuenta de quien la lanzó ya no existe o no está activa", job.getId());
            return null;
        }
        if (job.getStatus() == UserImportJob.Status.PENDING) job.markStarted();
        return new Launch(job.getId(), job.getCreatedBy(), job.getCreatedByLocale(), job.isSendWelcome());
    }

    private void finishIfDone(UUID jobId) {
        UserImportJob job = lockJob(jobId);
        if (job.isActive() && rows.countByJobIdAndStatus(jobId, UserImportRow.Status.PENDING) == 0) job.markCompleted();
    }

    private void processPerson(Launch launch, String emailKey) {
        UUID jobId = launch.jobId();
        Person person;
        try {
            person = step.execute(s -> revalidate(jobId, emailKey));
        } catch (RuntimeException e) {
            log.warn("Carga masiva {}: no se pudo revalidar una persona: {}", jobId, e.toString());
            failPerson(jobId, emailKey, UNEXPECTED_ERROR);
            return;
        }
        if (person == null) return;   // sin filas pendientes (otra réplica) o ninguna sigue siendo válida
        afterRevalidation.run();

        Account account;
        try {
            account = step.execute(s -> account(launch, person));
        } catch (DomainException e) {
            failPerson(jobId, emailKey, accountProblem(e));
            return;
        } catch (RuntimeException e) {
            log.warn("Carga masiva {}: no se pudo crear o usar la cuenta de una persona: {}", jobId, e.toString());
            failPerson(jobId, emailKey, UNEXPECTED_ERROR);
            return;
        }
        if (account == null) return;

        for (Pending row : person.rows()) {
            AtomicReference<String> stage = new AtomicReference<>();
            try {
                step.executeWithoutResult(s -> apply(jobId, emailKey, row, account, stage));
            } catch (RuntimeException e) {
                if (!(e instanceof DomainException)) log.warn("Carga masiva {}: no se pudo aplicar una fila: {}", jobId, e.toString());
                step.executeWithoutResult(s -> failRow(jobId, emailKey, row, stage.get(), e));
            }
        }
    }

    /** Paso 1: la revalidación con todas las filas de la persona (la primera da los datos de la cuenta, aunque ya tenga error). */
    private Person revalidate(UUID jobId, String emailKey) {
        UserImportJob job = lockJob(jobId);
        List<UserImportRow> pending = rows.lockPendingOf(jobId, emailKey);
        if (pending.isEmpty()) return null;
        List<UserImportRow> all = rows.findByJobIdAndEmailKeyOrderByLine(jobId, emailKey);
        Map<Integer, RowCheck> byLine = new HashMap<>();
        for (RowCheck c : validator.validate(all.stream().map(UserImportService::parsed).toList())) byLine.put(c.line(), c);

        // la cuenta la creó esta carga en una pasada anterior (que se cortó antes de las asignaciones): su rol no se ignoró
        Account annotated = annotatedAccount(pending);
        boolean createdHere = annotated != null && annotated.outcome() == UserImportRow.Outcome.CREATED;
        List<Pending> ok = new ArrayList<>();
        RowCheck first = null;
        int errors = 0;
        for (UserImportRow r : pending) {
            RowCheck c = byLine.get(r.getLine());
            List<String> notes = new ArrayList<>(c.notes());
            if (createdHere) notes.remove(RowValidator.ROLE_IGNORED_EXISTING);
            if (c.outcome() == RowValidator.Outcome.ERROR) {
                r.resolve(UserImportRow.Outcome.ERROR, UserImportService.keys(c.problems()), UserImportService.keys(notes), r.getUserId(),
                        r.getUsername());
                errors++;
            } else {
                if (first == null) first = c;
                ok.add(new Pending(r.getId(), r.getLine(), c.plan(), UserImportService.keys(notes)));
            }
        }
        job.addCounts(ok.isEmpty() ? 1 : 0, 0, 0, errors);
        if (ok.isEmpty()) return null;
        return new Person(emailKey, first.outcome(), first.username(), first.plan(), ok);
    }

    /** La cuenta ya anotada en las filas de la persona por un paso 2 que llegó a confirmarse (esta pasada u otra), o nula. */
    private static Account annotatedAccount(List<UserImportRow> personRows) {
        return personRows.stream().filter(r -> r.getUserId() != null).findFirst()
                .map(r -> new Account(r.getUserId(), r.getUsername(), r.getOutcome())).orElse(null);
    }

    /**
     * Paso 2: la cuenta. Crear pasa por el tope del plan (su candado dura hasta el commit de este paso) y exige {@code users:manage}.
     * Lo que manda es lo que dicen las filas recién bloqueadas, no la revalidación: si otra pasada (otra réplica, o una anterior que se
     * cortó) ya anotó la cuenta, se usa esa sin volver a crearla, encolarla ni contarla.
     */
    private Account account(Launch launch, Person person) {
        UserImportJob job = lockJob(launch.jobId());
        List<UserImportRow> pending = rows.lockPendingOf(launch.jobId(), person.emailKey());
        if (pending.isEmpty()) return null;
        Account annotated = annotatedAccount(pending);
        if (annotated != null) return annotated;
        Plan plan = person.account();
        Account account;
        if (person.outcome() == RowValidator.Outcome.EXISTING) {
            UserAccount existing = accounts.findByLogin(plan.email()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            account = new Account(existing.id(), existing.username(), UserImportRow.Outcome.EXISTING);
            job.addCounts(0, 0, 1, 0);
        } else {
            if (!permissions.has(launch.launcher(), Capabilities.USERS_MANAGE)) throw new DomainException(ErrorCode.FORBIDDEN);
            UserAccount created = accounts.createWithoutPassword(
                    new NewUserWithoutPassword(person.username(), plan.email(), plan.displayName(), plan.locale(),
                            plan.nationalId()));
            if (plan.roleCode() != null) permissions.assignRole(created.id(), plan.roleCode(), permissions.systemNodeId(), "manual", "");
            if (launch.sendWelcome()) welcomeQueue.enqueue(List.of(created.id()), launch.jobId());
            account = new Account(created.id(), created.username(), UserImportRow.Outcome.CREATED);
            job.addCounts(0, 1, 0, 0);
        }
        for (UserImportRow r : pending) r.assignAccount(account.outcome(), account.userId(), account.username());
        return account;
    }

    /** Paso 3: la cohorte y la matrícula de una fila; la fila queda cerrada con el resultado de la cuenta. */
    private void apply(UUID jobId, String emailKey, Pending row, Account account, AtomicReference<String> stage) {
        UserImportJob job = lockJob(jobId);
        UserImportRow r = rows.lockPending(row.rowId()).orElse(null);
        if (r == null) return;
        Plan plan = row.plan();
        if (plan.cohortId() != null) {
            stage.set(COHORT_STAGE);
            roster.addToCohort(plan.cohortId(), account.userId());
        }
        if (plan.courseId() != null) {
            stage.set(COURSE_STAGE);
            roster.enrol(plan.courseId(), account.userId(), plan.courseRoleCode(), plan.groupId());
        }
        r.resolve(account.outcome(), null, row.note(), account.userId(), account.username());
        closePersonIfDone(job, emailKey, 0);
    }

    /** Una fila cuya asignación falló: error con su motivo; la cuenta ya creada se conserva y se anota. */
    private void failRow(UUID jobId, String emailKey, Pending row, String stage, RuntimeException e) {
        UserImportJob job = lockJob(jobId);
        UserImportRow r = rows.lockPending(row.rowId()).orElse(null);
        if (r == null) return;
        String problem = e instanceof DomainException d && d.code() == ErrorCode.NOT_FOUND ? missingReference(jobId, emailKey, row.line()) : null;
        if (problem == null) problem = rowProblem(stage, e);
        r.resolve(UserImportRow.Outcome.ERROR, problem, row.note(), r.getUserId(), r.getUsername());
        closePersonIfDone(job, emailKey, 1);
    }

    /**
     * Qué referencia de la fila desapareció tras revalidarla (cohorte, curso, paralelo o rol de curso): se vuelve a validar y se toman
     * sus problemas. Nulo si la validación ya no ve ninguno (el motivo sale entonces del código y la puerta).
     */
    private String missingReference(UUID jobId, String emailKey, int line) {
        List<UserImportRow> all = rows.findByJobIdAndEmailKeyOrderByLine(jobId, emailKey);
        return validator.validate(all.stream().map(UserImportService::parsed).toList()).stream()
                .filter(c -> c.line() == line && c.outcome() == RowValidator.Outcome.ERROR)
                .map(c -> UserImportService.keys(c.problems())).findFirst().orElse(null);
    }

    /** Todas las filas pendientes de la persona con el mismo motivo (sin cuenta no hay asignaciones). */
    private void failPerson(UUID jobId, String emailKey, String problem) {
        step.executeWithoutResult(s -> {
            UserImportJob job = lockJob(jobId);
            List<UserImportRow> pending = rows.lockPendingOf(jobId, emailKey);
            if (pending.isEmpty()) return;
            for (UserImportRow r : pending) r.resolve(UserImportRow.Outcome.ERROR, problem, null, r.getUserId(), r.getUsername());
            job.addCounts(1, 0, 0, pending.size());
        });
    }

    private void closePersonIfDone(UserImportJob job, String emailKey, int errors) {
        boolean done = rows.countByJobIdAndEmailKeyAndStatus(job.getId(), emailKey, UserImportRow.Status.PENDING) == 0;
        job.addCounts(done ? 1 : 0, 0, 0, errors);
    }

    private UserImportJob lockJob(UUID jobId) {
        return jobs.lock(jobId).orElseThrow(() -> new IllegalStateException("El trabajo de carga " + jobId + " ya no existe"));
    }

    private static String accountProblem(DomainException e) {
        return switch (e.code()) {
            case PLAN_LIMIT_REACHED -> NO_SEATS;
            case CONFLICT -> ACCOUNT_CONFLICT;
            case FORBIDDEN -> USERS_FORBIDDEN;
            case NOT_FOUND -> RowValidator.ROLE_NOT_FOUND;   // el rol desapareció entre la validación y el alta
            default -> UNEXPECTED_ERROR;
        };
    }

    /** El motivo de una asignación que falló, según en qué puerta (cohorte o curso) y con qué código. */
    private static String rowProblem(String stage, RuntimeException e) {
        if (!(e instanceof DomainException d) || stage == null) return UNEXPECTED_ERROR;
        boolean cohort = COHORT_STAGE.equals(stage);
        return switch (d.code()) {
            case FORBIDDEN -> cohort ? RowValidator.COHORT_FORBIDDEN : RowValidator.COURSE_FORBIDDEN;
            case NOT_FOUND -> cohort ? RowValidator.COHORT_NOT_FOUND : RowValidator.COURSE_NOT_FOUND;
            case COURSE_READ_ONLY -> RowValidator.COURSE_READ_ONLY;
            case GROUP_MEMBERSHIP_PROTECTED -> GROUP_PROTECTED;
            default -> UNEXPECTED_ERROR;
        };
    }

    /** Solo para las pruebas del paquete: fija el gancho que corre tras revalidar a cada persona. */
    void afterRevalidation(Runnable hook) {
        this.afterRevalidation = hook;
    }

    /** Ejecuta {@code work} como {@code principal} (como lo deja la autenticación por JWT) y restaura el contexto anterior. */
    private static <T> T asUser(AuthenticatedPrincipal principal, Supplier<T> work) {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        SecurityContextHolder.setContext(context);
        try {
            return work.get();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }
}
