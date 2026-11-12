package cloud.aulasvirtuales.lms.userimport.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.RoleView;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CohortLookup;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.GroupLookup;
import cloud.aulasvirtuales.lms.enrollment.Roster;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.userimport.internal.UserCsv.ParsedRow;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * El validador único de la carga masiva: la vista previa y la carga (que vuelve a validar a cada persona al procesarla) ejecutan este
 * mismo código. Dice, por fila, si crearía una cuenta ({@link Outcome#CREATE}), usaría una existente ({@link Outcome#EXISTING}) o es un
 * error con sus motivos, y deja resuelto lo que la carga necesita ({@link Plan}). No escribe nada.
 * <p>
 * Actúa en la institución del contexto y con los permisos vivos del usuario actual ({@code AuthenticatedPrincipal.current()}): sirve
 * igual dentro de una petición que en un hilo de fondo con {@code TenantContext} y {@code SecurityContext} fijados. Cada llamada a
 * {@link #validate} resuelve referencias y permisos una vez por valor distinto.
 * <p>
 * Reglas (plan, decisiones 2–8): las filas se agrupan por correo sin distinguir mayúsculas y los datos de la cuenta salen de la
 * primera; un error de la cuenta nueva (nombre, usuario, rol, idioma) es de todas sus filas. El {@code usuario} indicado se pasa a
 * minúsculas (con nota); si falta, se deriva de la parte local del correo sin chocar con la institución ni con una fila anterior del
 * archivo. {@code rol} exige {@code roles:manage} y en una cuenta existente se ignora (con nota); cohorte exige {@code cohort:manage};
 * curso exige {@code enrol:manage} en el curso sin restricción de paralelo (y {@code group:manage} con paralelo), como matricular a
 * mano; el periodo cerrado del curso es un error de la fila.
 */
@Component
public class RowValidator {

    public enum Outcome { CREATE, EXISTING, ERROR }

    /**
     * Lo resuelto para aplicar una fila sin error. Los datos de la cuenta ({@code email}, {@code displayName}, {@code locale},
     * {@code roleCode}) salen de la primera fila de la persona y solo cuentan en una cuenta nueva ({@code roleCode} y {@code locale} son
     * nulos en una existente); {@code courseRoleCode} nulo usa el rol del método manual del curso.
     */
    public record Plan(String email, String displayName, String locale, String nationalId, String roleCode, UUID cohortId, UUID courseId,
                       String courseRoleCode, UUID groupId) { }

    /**
     * Resultado de una fila. {@code emailKey}: el correo en minúsculas (nulo si falta o la fila no se pudo leer). {@code username}: el
     * de la cuenta existente o el que tendrá la nueva (nulo si no hay correo válido). {@code problems} y {@code notes} son claves
     * ({@code import.problem.<clave>}, {@code import.note.<clave>}). {@code plan} es nulo en una fila con error.
     */
    public record RowCheck(int line, String emailKey, Outcome outcome, String username, List<String> problems, List<String> notes,
                           Plan plan) { }

    public static final String EMAIL_MISSING = "email-missing";
    public static final String EMAIL_INVALID = "email-invalid";
    public static final String NAME_MISSING = "name-missing";
    public static final String USERNAME_INVALID = "username-invalid";
    public static final String USERNAME_TAKEN = "username-taken";
    public static final String ROLE_NOT_FOUND = "role-not-found";
    public static final String ROLE_FORBIDDEN = "role-forbidden";
    public static final String COHORT_NOT_FOUND = CohortLookup.NOT_FOUND;
    public static final String COHORT_AMBIGUOUS = CohortLookup.AMBIGUOUS;
    public static final String COHORT_FORBIDDEN = "cohort-forbidden";
    public static final String COURSE_NOT_FOUND = "course-not-found";
    public static final String COURSE_FORBIDDEN = "course-forbidden";
    public static final String COURSE_READ_ONLY = "course-read-only";
    public static final String COURSE_ROLE_NOT_FOUND = "course-role-not-found";
    public static final String GROUP_WITHOUT_COURSE = "group-without-course";
    public static final String GROUP_NOT_FOUND = GroupLookup.NOT_FOUND;
    public static final String GROUP_FORBIDDEN = "group-forbidden";
    public static final String LOCALE_INVALID = "locale-invalid";
    private static final int NATIONAL_ID_MAX = 30;
    public static final String NATIONAL_ID_INVALID = "national-id-invalid";
    public static final String PARSE_ERROR = UserCsv.PARSE_ERROR;
    public static final String CELL_TOO_LONG = UserCsv.CELL_TOO_LONG;

    public static final String ROLE_IGNORED_EXISTING = "role-ignored-existing";
    public static final String ACCOUNT_DATA_IGNORED = "account-data-ignored";
    /** Ruling 1: el {@code usuario} del archivo traía mayúsculas y se usa en minúsculas. */
    public static final String USERNAME_LOWERCASED = "username-lowercased";

    public static final List<String> PROBLEMS = List.of(EMAIL_MISSING, EMAIL_INVALID, NAME_MISSING, USERNAME_INVALID, USERNAME_TAKEN,
            ROLE_NOT_FOUND, ROLE_FORBIDDEN, COHORT_NOT_FOUND, COHORT_AMBIGUOUS, COHORT_FORBIDDEN, COURSE_NOT_FOUND, COURSE_FORBIDDEN,
            COURSE_READ_ONLY, COURSE_ROLE_NOT_FOUND, GROUP_WITHOUT_COURSE, GROUP_NOT_FOUND, GROUP_FORBIDDEN, LOCALE_INVALID, NATIONAL_ID_INVALID, PARSE_ERROR,
            CELL_TOO_LONG);
    /** {@code rol_curso} sin {@code curso}: no tiene efecto. */
    public static final String COURSE_ROLE_WITHOUT_COURSE = "course-role-without-course";
    public static final List<String> NOTES = List.of(ROLE_IGNORED_EXISTING, ACCOUNT_DATA_IGNORED, USERNAME_LOWERCASED,
            COURSE_ROLE_WITHOUT_COURSE);

    /**
     * Los mismos formatos que exige {@code UserAccounts.createWithoutPassword}. El correo se mide antes de evaluar la expresión: con una
     * cadena hostil (p. ej. {@code x@.a.a.a…@}) retrocede de forma cuadrática. Esta regla y la del alta a mano ({@code @Email} del
     * formulario) no aceptan exactamente las mismas direcciones (límite conocido, runbook §41): con el tope de 254 la diferencia es inocua.
     */
    static final Pattern USERNAME_FORMAT = Pattern.compile("^[a-z0-9._-]{3,64}$");
    static final Pattern EMAIL_FORMAT = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    /** Lo más largo que puede ser una dirección de correo (RFC 5321). */
    static final int EMAIL_MAX = 254;
    static final int USERNAME_MAX = 64;
    private static final List<String> PLATFORM_LOCALES = List.of("es", "en");

    private final UserAccounts accounts;
    private final Permissions permissions;
    private final Courses courses;
    private final Roster roster;
    private final CourseGroups courseGroups;
    private final TenantLookup tenants;

    public RowValidator(UserAccounts accounts, Permissions permissions, Courses courses, Roster roster, CourseGroups courseGroups,
                        TenantLookup tenants) {
        this.accounts = accounts;
        this.permissions = permissions;
        this.courses = courses;
        this.roster = roster;
        this.courseGroups = courseGroups;
        this.tenants = tenants;
    }

    /** Un resultado por fila, en el orden de las líneas. */
    public List<RowCheck> validate(List<ParsedRow> rows) {
        return new Run().validate(rows);
    }

    /**
     * Nombre de usuario derivado de la parte local del correo (decisión 8): sin tildes, en minúsculas, lo que no está en
     * {@code [a-z0-9._-]} pasa a «.», los puntos repetidos colapsan y se quitan los de los extremos; con menos de 3 caracteres se
     * completa con dígitos; como mucho 64; si {@code taken} lo da por ocupado, se añade 2, 3… recortando para no pasar de 64.
     */
    static String deriveUsername(String email, Predicate<String> taken) {
        String local = email.substring(0, email.lastIndexOf('@'));
        String base = Normalizer.normalize(local, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9._-]", ".").replaceAll("\\.{2,}", ".").replaceAll("^\\.+|\\.+$", "");
        if (base.length() > USERNAME_MAX) base = base.substring(0, USERNAME_MAX).replaceAll("\\.+$", "");
        StringBuilder padded = new StringBuilder(base);
        for (int d = 1; padded.length() < 3; d++) padded.append(d);
        base = padded.toString();
        String candidate = base;
        for (int n = 2; taken.test(candidate); n++) {
            String suffix = Integer.toString(n);
            candidate = base.substring(0, Math.min(base.length(), USERNAME_MAX - suffix.length())) + suffix;
        }
        return candidate;
    }

    private static String lower(String s) { return s.toLowerCase(Locale.ROOT); }

    private static boolean differs(String first, String other, boolean ignoreCase) {
        if (other == null) return false;
        if (first == null) return true;
        return ignoreCase ? !first.equalsIgnoreCase(other) : !first.equals(other);
    }

    /** Una validación: cachés de referencias y permisos, y los usuarios que ya se llevan las personas anteriores del archivo. */
    private final class Run {
        private final UUID actor = AuthenticatedPrincipal.current().userId();
        private final Set<String> reservedUsernames = new HashSet<>();
        private final Map<String, Optional<CourseView>> coursesByRef = new HashMap<>();
        private final Map<String, CohortLookup> cohortsByRef = new HashMap<>();
        private final Map<String, GroupLookup> groupsByRef = new HashMap<>();
        private final Map<UUID, Boolean> canEnrol = new HashMap<>();
        private final Map<UUID, Boolean> canGroup = new HashMap<>();
        private Boolean canRoles;
        private Boolean canCohort;
        private Map<String, String> roleCodes;
        private Map<String, String> courseRoleCodes;
        private TenantInfo tenant;

        List<RowCheck> validate(List<ParsedRow> rows) {
            List<RowCheck> out = new ArrayList<>();
            Map<String, List<ParsedRow>> byPerson = new LinkedHashMap<>();
            for (ParsedRow row : rows) {
                if (row.parseProblem() != null) {
                    out.add(error(row, null, row.parseProblem()));
                } else if (row.email() == null) {
                    out.add(error(row, null, EMAIL_MISSING));
                } else if (row.email().length() > EMAIL_MAX || !EMAIL_FORMAT.matcher(row.email()).matches()) {
                    out.add(error(row, lower(row.email()), EMAIL_INVALID));
                } else {
                    byPerson.computeIfAbsent(lower(row.email()), k -> new ArrayList<>()).add(row);
                }
            }
            // por orden de la primera fila de cada persona: así «una fila anterior del archivo» se lleva antes su usuario
            byPerson.forEach((emailKey, personRows) -> out.addAll(person(emailKey, personRows)));
            out.sort(Comparator.comparingInt(RowCheck::line));
            return out;
        }

        private RowCheck error(ParsedRow row, String emailKey, String problem) {
            return new RowCheck(row.line(), emailKey, Outcome.ERROR, null, List.of(problem), List.of(), null);
        }

        private List<RowCheck> person(String emailKey, List<ParsedRow> rows) {
            ParsedRow first = rows.get(0);
            Optional<UserAccount> existing = accounts.findByLogin(first.email());
            List<String> accountProblems = new ArrayList<>();
            List<String> firstNotes = new ArrayList<>();
            String username;
            String roleCode = null;
            String locale = null;
            if (existing.isPresent()) {
                username = existing.get().username();
            } else {
                if (first.name() == null) accountProblems.add(NAME_MISSING);
                if (first.username() != null) {
                    username = lower(first.username());
                    if (!username.equals(first.username())) firstNotes.add(USERNAME_LOWERCASED);
                    if (!USERNAME_FORMAT.matcher(username).matches()) accountProblems.add(USERNAME_INVALID);
                    else if (usernameTaken(username)) accountProblems.add(USERNAME_TAKEN);
                } else {
                    username = deriveUsername(first.email(), this::usernameTaken);
                }
                if (first.role() != null) {
                    // el permiso antes que la búsqueda: sin roles:manage no se averigua qué roles existen
                    if (!canRoles()) accountProblems.add(ROLE_FORBIDDEN);
                    else if ((roleCode = roleCodes().get(lower(first.role()))) == null) accountProblems.add(ROLE_NOT_FOUND);
                }
                if (first.locale() == null) {
                    locale = defaultLocale();
                } else if (supportedLocales().contains(lower(first.locale()))) {
                    locale = lower(first.locale());
                } else {
                    accountProblems.add(LOCALE_INVALID);
                }
            }

            // la cédula solo cuenta al crear la cuenta (como el nombre); una cuenta existente no se toca
            if (existing.isEmpty() && first.nationalId() != null && first.nationalId().length() > NATIONAL_ID_MAX) {
                accountProblems.add(NATIONAL_ID_INVALID);
            }

            Outcome accountOutcome = existing.isPresent() ? Outcome.EXISTING : Outcome.CREATE;
            List<RowCheck> checks = new ArrayList<>();
            for (ParsedRow row : rows) {
                List<String> notes = new ArrayList<>(row == first ? firstNotes : List.of());
                if (existing.isPresent() && row.role() != null) notes.add(ROLE_IGNORED_EXISTING);
                if (row != first && (differs(first.name(), row.name(), false) || differs(first.username(), row.username(), true)
                        || differs(first.role(), row.role(), true) || differs(first.locale(), row.locale(), true))) {
                    notes.add(ACCOUNT_DATA_IGNORED);
                }
                if (row.course() == null && row.courseRole() != null) notes.add(COURSE_ROLE_WITHOUT_COURSE);
                List<String> problems = new ArrayList<>(accountProblems);
                Assignment a = assignment(row, problems);
                Outcome outcome = problems.isEmpty() ? accountOutcome : Outcome.ERROR;
                Plan plan = outcome == Outcome.ERROR ? null
                        : new Plan(first.email(), first.name(), locale, existing.isPresent() ? null : first.nationalId(), roleCode, a.cohortId, a.courseId, a.courseRoleCode, a.groupId);
                checks.add(new RowCheck(row.line(), emailKey, outcome, username, List.copyOf(problems), List.copyOf(notes), plan));
            }
            // solo una cuenta que la carga creará se lleva su usuario (una persona sin ninguna fila válida no se crea)
            if (existing.isEmpty() && checks.stream().anyMatch(c -> c.outcome() != Outcome.ERROR)) reservedUsernames.add(username);
            return checks;
        }

        private record Assignment(UUID cohortId, UUID courseId, String courseRoleCode, UUID groupId) { }

        /** Cohorte, curso, rol de curso y paralelo de la fila, en el orden de las puertas de su acción a mano. */
        private Assignment assignment(ParsedRow row, List<String> problems) {
            UUID cohortId = null;
            if (row.cohort() != null) {
                if (!canCohort()) {
                    problems.add(COHORT_FORBIDDEN);
                } else {
                    CohortLookup lookup = cohortsByRef.computeIfAbsent(row.cohort(), roster::resolveCohort);
                    if (lookup.problem() != null) problems.add(lookup.problem()); else cohortId = lookup.cohortId();
                }
            }
            if (row.course() == null) {
                if (row.group() != null) problems.add(GROUP_WITHOUT_COURSE);
                return new Assignment(cohortId, null, null, null);
            }
            Optional<CourseView> found = coursesByRef.computeIfAbsent(row.course(), courses::findByRef);
            if (found.isEmpty()) {
                problems.add(COURSE_NOT_FOUND);
                return new Assignment(cohortId, null, null, null);
            }
            CourseView course = found.get();
            if (!canEnrol(course)) {
                problems.add(COURSE_FORBIDDEN);
                return new Assignment(cohortId, null, null, null);
            }
            boolean groupAllowed = row.group() == null || canGroup(course);
            if (!groupAllowed) problems.add(GROUP_FORBIDDEN);
            if (course.readOnly()) problems.add(COURSE_READ_ONLY);
            String courseRoleCode = null;
            if (row.courseRole() != null && (courseRoleCode = courseRoleCodes().get(lower(row.courseRole()))) == null) {
                problems.add(COURSE_ROLE_NOT_FOUND);
            }
            UUID groupId = null;
            if (row.group() != null && groupAllowed) {
                GroupLookup lookup = groupsByRef.computeIfAbsent(course.id() + "\u0000" + row.group(), k -> roster.resolveGroup(course.id(), row.group()));
                if (lookup.problem() != null) problems.add(lookup.problem()); else groupId = lookup.groupId();
            }
            return new Assignment(cohortId, course.id(), courseRoleCode, groupId);
        }

        private boolean usernameTaken(String username) {
            return reservedUsernames.contains(username) || accounts.findByLogin(username).isPresent();
        }

        private boolean canRoles() {
            if (canRoles == null) canRoles = permissions.has(actor, Capabilities.ROLES_MANAGE);
            return canRoles;
        }

        private boolean canCohort() {
            if (canCohort == null) canCohort = permissions.has(actor, Capabilities.COHORT_MANAGE);
            return canCohort;
        }

        /** Las puertas de matricular a mano: {@code enrol:manage} en el curso y sin la vista limitada a sus paralelos. */
        private boolean canEnrol(CourseView c) {
            return canEnrol.computeIfAbsent(c.id(), id -> permissions.has(actor, Capabilities.ENROL_MANAGE, c.nodeId())
                    && !courseGroups.isRestricted(actor, c.id()));
        }

        private boolean canGroup(CourseView c) {
            return canGroup.computeIfAbsent(c.id(), id -> permissions.has(actor, Capabilities.GROUP_MANAGE, c.nodeId()));
        }

        private Map<String, String> roleCodes() {
            if (roleCodes == null) roleCodes = byLowerCode(permissions.roles());
            return roleCodes;
        }

        private Map<String, String> courseRoleCodes() {
            if (courseRoleCodes == null) courseRoleCodes = byLowerCode(permissions.courseRoles());
            return courseRoleCodes;
        }

        private static Map<String, String> byLowerCode(List<RoleView> roles) {
            Map<String, String> codes = new HashMap<>();
            for (RoleView r : roles) codes.putIfAbsent(lower(r.code()), r.code());
            return codes;
        }

        private TenantInfo tenant() {
            if (tenant == null) tenant = tenants.require();
            return tenant;
        }

        /** Los idiomas de la institución (sin ninguno configurado, los de la plataforma, como al crear la cuenta). */
        private List<String> supportedLocales() {
            List<String> supported = tenant().supportedLocales();
            return supported == null || supported.isEmpty() ? PLATFORM_LOCALES : supported;
        }

        private String defaultLocale() {
            String d = tenant().defaultLocale();
            return d != null && supportedLocales().contains(d) ? d : supportedLocales().get(0);
        }
    }
}
