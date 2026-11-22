package cloud.aulasvirtuales.lms.gradebook.internal;

import static cloud.aulasvirtuales.lms.gradebook.internal.ValidationErrors.invalid;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.BookCell;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.CellOut;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Column;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Computed;
import cloud.aulasvirtuales.lms.gradebook.internal.CourseBook.Snapshot;
import cloud.aulasvirtuales.lms.gradebook.internal.GradebookReader.Grade;
import cloud.aulasvirtuales.lms.gradebook.internal.GradebookReader.Sheet;
import cloud.aulasvirtuales.lms.gradebook.internal.GradebookReader.SheetRow;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureService.Model;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Cat;
import cloud.aulasvirtuales.lms.gradebook.internal.StructureStore.Itm;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.csv.CsvWriter;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: GradebookCsv
 *
 * El libro en CSV (spec frente E §8, §9; Ruling 32): exportar la cuadrícula e importar notas de ítems manuales y cualitativos con vista
 * previa.
 *
 * *Exportar* ({@code assignment:grade} o {@code grades:viewall}): las mismas filas que la cuadrícula (cualquier estado de
 * matrícula, paralelos de quien mira, {@code group}), por nombre. Columnas: usuario, nombre, cédula (solo si alguna fila la tiene), cada
 * ítem en el orden del libro, el total de cada categoría, el total del curso y su equivalencia. {@code official} (por defecto) deja fuera
 * lo que el estudiante no ve (dentro de un bloque cerrado, lo que no veía al cerrar: Ruling 29) y usa los totales oficiales; {@code full}
 * es la vista previa del docente. Las celdas llevan los puntos del ítem; los totales, el valor en la escala efectiva del curso; todo con 2
 * decimales (mitad hacia arriba) y coma decimal, como lo abre una hoja de cálculo configurada en español (por eso el separador es
 * {@code ;}). «Sin nota», pendiente, entregada sin calificar y exonerada quedan vacías (nunca 0); cerrada sin entrega es 0. UTF-8 con BOM y
 * defensa contra fórmulas ({@link CsvWriter}).
 *
 * *Importar* ({@code assignment:grade} y un curso editable): UTF-8 (con o sin BOM), como mucho {@value #MAX_BYTES} bytes y
 * {@value #MAX_ROWS} filas de datos (si no, 422 {@code IMPORT_FILE_INVALID} con su {@code reason}). El separador lo decide la cabecera
 * (como la carga de usuarios: {@code ;} si tiene, fuera de comillas, más {@code ;} que {@code ,}); los decimales con punto o coma (si
 * algún número del archivo lleva coma decimal, «1.000» es un error {@code not_a_number}: podría ser mil). La persona va por la columna
 * «usuario» o «correo» (sin distinguir mayúsculas); las columnas de ítems por el nombre del ítem (sin distinguir mayúsculas, en NFC). Una
 * columna de una tarea, de un total o desconocida se ignora con un aviso; nombre y cédula se ignoran sin aviso. Las etiquetas de un
 * cualitativo se reconocen sin distinguir mayúsculas (en NFC) y se guardan como las escribió el docente.
 *
 * Reglas (Ruling 32): una celda en blanco no cambia nada (la importación nunca borra una nota); no hay versiones (gana la última
 * escritura); solo se escriben las celdas cuyo valor cambia, por {@link CellService#importCell} (historial {@code IMPORT} y evento por
 * cambio real). Una persona que no es estudiante del curso o que quien importa no ve por sus paralelos es un error de su fila, con el mismo
 * motivo en los dos casos (como el 404 de la cuadrícula: no se revela quién está en otro paralelo). Un valor que cambia una celda de un
 * bloque cerrado es un error de esa celda si la persona tiene foto de él; el mismo valor que ya tiene (o que muestra su foto) no lo es.
 * Quien no tiene foto (se matriculó después del cierre) se importa allí como en un bloque abierto, igual que en la cuadrícula (Ruling 44).
 * Como en la carga masiva de usuarios, una fila con algún problema no se aplica entera y las demás sí; si ninguna fila es válida, 422
 * {@code no-valid-rows}. La vista previa no escribe nada (transacción de solo lectura). Bloqueos: la raíz compartida, luego las filas de
 * los ítems y luego las celdas por (ítem, persona), los uuid en el orden de Postgres; entre importaciones y con la cuadrícula (que toma un
 * solo ítem) el orden es el mismo.
 *
 * Un campo entre comillas puede seguir en las líneas siguientes (RFC 4180, con tope); una línea cuyas comillas no se cierran dentro
 * del tope es un error de esa fila ({@code parse_error}).
 */
@Service
public class GradebookCsv {

    /** 2 MiB. */
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    /** Filas de datos (sin la cabecera ni las líneas en blanco). */
    public static final int MAX_ROWS = 5000;

    private static final Locale ES = Locale.forLanguageTag("es");
    private static final Locale EN = Locale.forLanguageTag("en");
    private static final int MAX_SLUG = 40;
    private static final Pattern NUMBER = Pattern.compile("\\d{1,7}(?:[.,]\\d+)?");
    /** «1.000»: con coma decimal en el archivo, un punto seguido de 3 cifras es un separador de miles ambiguo. */
    private static final Pattern THOUSANDS = Pattern.compile("\\d{1,3}\\.\\d{3}");
    private static final Pattern COMMA_DECIMAL = Pattern.compile("\\d+,\\d+");
    /** Orden de los uuid como en Postgres ({@code ORDER BY id}): bytes sin signo, igual que el texto en minúsculas. */
    private static final Comparator<UUID> PG_ORDER = Comparator.comparing(UUID::toString);
    /** Columnas de la cabecera como mucho (si no, 422 {@code too-many-columns}). */
    public static final int MAX_COLUMNS = 1000;
    static final int MAX_QUOTED_LINES = 50;
    static final int MAX_QUOTED_CHARS = 64 * 1024;
    private static final Set<String> USERNAME = Set.of("usuario", "username", "user");
    private static final Set<String> EMAIL = Set.of("correo", "email", "e-mail", "correo electronico");
    private static final Set<String> NAME = Set.of("nombre", "name");
    private static final Set<String> NATIONAL_ID = Set.of("cedula", "documento", "document", "national id", "id number");

    public record Export(String filename, byte[] content) { }

    /** Una columna de la cabecera que no se importa; {@code position} desde 1. */
    public record Warning(int position, String column, String reason) { }

    /**
     * Una celda no vacía de una columna de ítem. {@code value}: normalizado ({@code 8.50}, la etiqueta del ítem) o tal como venía si es un
     * error; {@code outcome}: CHANGE, SAME, ERROR, o SKIPPED (válida, pero su fila tiene un problema y no se aplica).
     */
    public record CellResult(UUID itemId, String column, String value, String outcome, String problem) { }

    /**
     * Una fila de datos ({@code line}: la cabecera es la 1). {@code person}: el usuario o correo tal como venía; {@code userId} y
     * {@code name} solo si la persona se encontró. {@code outcome}: ERROR (no se aplica), CHANGES o UNCHANGED.
     */
    public record RowResult(int line, String person, UUID userId, String name, String outcome, List<String> problems, List<CellResult> cells) { }

    /** {@code changedCells}: las que cambiarían (vista previa) o las que se escribieron (importación). */
    public record Summary(int rows, int errorRows, int changedRows, int changedCells) { }

    public record ImportResult(boolean applied, List<Warning> warnings, List<RowResult> rows, Summary summary) { }

    record Parsed(List<String> header, List<Line> rows) { }

    /** {@code cells} nulo: la línea no se pudo leer. */
    record Line(int line, List<String> cells) { }

    /** Columnas que se usan: la de usuario, la de correo (-1 si no hay) y cada columna de ítem por posición. */
    private record Header(int username, int email, Map<Integer, UUID> items, List<Warning> warnings) { }

    private record Change(UUID itemId, UUID userId, BigDecimal points, String label) { }

    private final GradebookReader reader;
    private final Courses courses;
    private final Permissions permissions;
    private final CourseGroups groups;
    private final Enrollments enrollments;
    private final UserAccounts accounts;
    private final StructureService structure;
    private final StructureStore structureStore;
    private final GradebookReadStore readStore;
    private final CellService cells;
    private final Messages messages;

    public GradebookCsv(GradebookReader reader, Courses courses, Permissions permissions, CourseGroups groups, Enrollments enrollments,
                        UserAccounts accounts, StructureService structure, StructureStore structureStore, GradebookReadStore readStore,
                        CellService cells, Messages messages) {
        this.reader = reader;
        this.courses = courses;
        this.permissions = permissions;
        this.groups = groups;
        this.enrollments = enrollments;
        this.accounts = accounts;
        this.structure = structure;
        this.structureStore = structureStore;
        this.readStore = readStore;
        this.cells = cells;
        this.messages = messages;
    }

    // ---- exportar

    /**
     * {@code view}: ausente u {@code official}, o {@code full} (otra cosa ⇒ 422, después del permiso); {@code group}: como en la
     * cuadrícula. {@code grades:viewall} sin calificar también exporta {@code full}: ya ve todas las columnas y la vista previa en la
     * cuadrícula (Ruling 36).
     */
    @Transactional
    public Export export(UUID courseId, String view, String group) {
        Sheet sheet = reader.sheet(courseId, group);           // primero el permiso (403), luego la vista (422)
        boolean official = view == null || view.isBlank() || "official".equals(view);
        if (!official && !"full".equals(view)) throw invalid("view", "invalid");
        CourseBook book = sheet.book();
        List<Column> columns = book.columns().stream().filter(c -> !official || shownToAnyone(c, sheet.rows())).toList();
        List<Cat> categories = book.categories().stream().filter(c -> !c.isRoot()).toList();
        boolean withId = sheet.rows().stream().anyMatch(r -> clean(r.account().nationalId()) != null);

        List<String> header = new ArrayList<>(List.of(messages.get("gradebook.csv.username"), messages.get("gradebook.csv.name")));
        if (withId) header.add(messages.get("gradebook.csv.national-id"));
        columns.forEach(c -> header.add(c.name()));
        categories.forEach(c -> header.add(messages.get("gradebook.csv.category-total", c.name())));
        header.add(messages.get("gradebook.csv.course-total"));
        header.add(messages.get("gradebook.csv.equivalence"));
        CsvWriter csv = new CsvWriter(';').row(header);
        for (SheetRow r : sheet.rows()) {
            Computed totals = official ? r.person().official() : r.person().preview();
            List<String> row = new ArrayList<>(List.of(r.account().username(), r.name()));
            if (withId) row.add(clean(r.account().nationalId()));
            for (Column c : columns) {
                CellOut cell = r.person().cells().get(c.ref());
                row.add(!official || sees(c, cell) ? cellText(c, cell) : null);
            }
            categories.forEach(c -> row.add(number(GradebookReader.grade(totals.categories().get(c.id()), sheet.scheme()))));
            Grade course = GradebookReader.grade(totals.root(), sheet.scheme());
            row.add(number(course));
            row.add(course == null || course.value() == null ? null : course.label());
            csv.row(row);
        }
        return new Export("calificaciones-" + slug(sheet.course().shortName()) + "-" + (official ? "official" : "full") + ".csv", csv.toBytes());
    }

    /**
     * ¿Ve el estudiante esta columna en su celda? Dentro de un bloque cerrado con su foto, lo que veía al cerrar (Ruling 29, como «Mis
     * notas»): una tarea que era borrador al cerrar no aparece aunque se publique después, y una que se oculta después sigue con su valor.
     * Fuera de una foto, lo que ve ahora.
     */
    private static boolean sees(Column col, CellOut cell) {
        return cell != null && cell.forStudentsAtClose() != null ? cell.forStudentsAtClose() : col.forStudents();
    }

    /** Una columna entra en la exportación oficial si alguna fila la ve (sin filas, si la ven ahora); quien no la ve la tiene vacía. */
    private static boolean shownToAnyone(Column col, List<SheetRow> rows) {
        if (rows.isEmpty()) return col.forStudents();
        return rows.stream().anyMatch(r -> sees(col, r.person().cells().get(col.ref())));
    }

    /** Puntos de la celda; cerrada sin entrega es 0; pendiente, entregada sin calificar y exonerada, vacía. */
    private static String cellText(Column col, CellOut cell) {
        if (cell == null) return null;
        return switch (cell.state()) {
            case "GRADED" -> cell.points() != null ? decimal(cell.points()) : cell.label();
            case "MISSED" -> col.counts() ? decimal(BigDecimal.ZERO) : null;
            default -> null;
        };
    }

    private static String number(Grade g) { return g == null || g.value() == null ? null : decimal(g.value()); }

    private static String decimal(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ','); }

    /** Nombre seguro para el archivo: sin tildes, en minúsculas, solo letras, cifras y guiones, acotado. */
    static String slug(String text) {
        String s = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        if (s.length() > MAX_SLUG) s = s.substring(0, MAX_SLUG);
        s = s.replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "curso" : s;
    }

    // ---- importar

    /** Lo que haría la importación, fila por fila y celda por celda. No escribe nada. */
    @Transactional(readOnly = true)
    public ImportResult preview(UUID courseId, byte[] csv) { return run(courseId, csv, false); }

    /** Aplica las filas sin problemas (las demás se saltan enteras); 422 {@code no-valid-rows} si no queda ninguna. */
    @Transactional
    public ImportResult apply(UUID courseId, byte[] csv) { return run(courseId, csv, true); }

    private ImportResult run(UUID courseId, byte[] content, boolean apply) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        if (!permissions.has(me, Capabilities.ASSIGNMENT_GRADE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        course.requireWritable();
        Parsed file = parse(content);
        Instant now = Instant.now();
        if (apply) structureStore.shareRoot(courseId);          // primero la raíz; como al calificar en la cuadrícula
        Model m = structure.readModel(course, now, apply);
        CourseBook book = new CourseBook(m);
        Header header = header(file.header(), m, book);
        // las filas de los ítems, compartidas y en el orden de id de Postgres (el del texto del uuid; el compareTo de UUID compara con
        // signo): máximo y etiquetas vigentes al validar
        Map<UUID, Itm> items = new HashMap<>();
        for (UUID id : header.items().values().stream().distinct().sorted(PG_ORDER).toList()) {
            items.put(id, apply ? structureStore.itemForShare(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)) : m.row(id).orElseThrow());
        }

        Set<UUID> students = enrollments.studentEnrolmentStates(courseId, now).keySet();
        Set<UUID> visible = groups.isRestricted(me, courseId) ? groups.visibleStudents(me, courseId, students) : students;
        Map<String, UserAccount> byUsername = new HashMap<>();
        Map<String, UserAccount> byEmail = new HashMap<>();
        for (UserAccount a : accounts.findAllById(visible)) {
            if (a.username() != null) byUsername.put(a.username().toLowerCase(Locale.ROOT), a);
            if (a.email() != null) byEmail.put(a.email().toLowerCase(Locale.ROOT), a);
        }
        Map<Integer, UserAccount> people = new HashMap<>();
        Map<Integer, String> personProblem = new HashMap<>();
        Set<UUID> seen = new HashSet<>();
        for (Line l : file.rows()) {
            if (l.cells() == null) {
                personProblem.put(l.line(), "parse_error");
                continue;
            }
            String u = value(l.cells(), header.username());
            String e = value(l.cells(), header.email());
            UserAccount byU = u == null ? null : byUsername.get(u.toLowerCase(Locale.ROOT));
            UserAccount byE = e == null ? null : byEmail.get(e.toLowerCase(Locale.ROOT));
            String problem;
            if (u == null && e == null) problem = "person_required";
            else if ((u != null && byU == null) || (e != null && byE == null)) problem = "person_not_found";
            else if (byU != null && byE != null && !byU.id().equals(byE.id())) problem = "person_mismatch";
            else problem = seen.add((byU != null ? byU : byE).id()) ? null : "duplicate_person";
            if (problem != null) personProblem.put(l.line(), problem);
            else people.put(l.line(), byU != null ? byU : byE);
        }
        List<UUID> userIds = people.values().stream().map(UserAccount::id).toList();
        Map<UUID, Map<UUID, BookCell>> current = readStore.cells(courseId, userIds);
        Map<UUID, Map<UUID, Snapshot>> photos = readStore.snapshots(book.closedCategoryIds(), userIds);

        // «1.000» con coma decimal en el archivo es ambiguo (¿mil?): se rechaza en vez de leerse como 1.00
        boolean commaDecimals = file.rows().stream().filter(l -> l.cells() != null).anyMatch(l -> header.items().entrySet().stream()
                .anyMatch(e -> "MANUAL".equals(items.get(e.getValue()).source()) && matches(COMMA_DECIMAL, value(l.cells(), e.getKey()))));
        List<RowResult> rows = new ArrayList<>();
        List<Change> changes = new ArrayList<>();
        int errorRows = 0;
        int changedRows = 0;
        for (Line l : file.rows()) {
            UserAccount person = people.get(l.line());
            Map<UUID, BookCell> live = person == null ? Map.of() : current.getOrDefault(person.id(), Map.of());
            Map<UUID, CellOut> shown = person == null ? Map.of()
                    : book.compute(Map.of(), live, photos.getOrDefault(person.id(), Map.of())).cells();
            List<String> problems = new ArrayList<>();
            if (personProblem.containsKey(l.line())) problems.add(personProblem.get(l.line()));
            List<CellResult> results = new ArrayList<>();
            List<Change> rowChanges = new ArrayList<>();
            boolean cellError = false;
            if (l.cells() != null) {
                for (Map.Entry<Integer, UUID> col : header.items().entrySet()) {
                    String raw = value(l.cells(), col.getKey());
                    if (raw == null) continue;                      // en blanco: sin cambio
                    Itm item = items.get(col.getValue());
                    String column = nfc(unguard(file.header().get(col.getKey()).strip()));
                    BigDecimal points = null;
                    String label = null;
                    String problem = null;
                    if ("MANUAL".equals(item.source())) {
                        if (!NUMBER.matcher(raw).matches() || (commaDecimals && THOUSANDS.matcher(raw).matches())) problem = "not_a_number";
                        else {
                            points = new BigDecimal(raw.replace(',', '.'));
                            if (points.stripTrailingZeros().scale() > 2) problem = "too_many_decimals";
                            else if (item.maxPoints() == null || points.compareTo(item.maxPoints()) > 0) problem = "above_max";
                            else points = points.setScale(2);
                        }
                    } else {
                        String wanted = nfc(raw);
                        label = item.labels() == null ? null : item.labels().stream().filter(x -> nfc(x).equalsIgnoreCase(wanted)).findFirst().orElse(null);
                        if (label == null) problem = "not_a_label";
                    }
                    String outcome = null;
                    if (problem == null && person != null) {
                        boolean same = same(live.get(item.id()), points, label);
                        // un bloque cerrado solo bloquea a quien tiene foto de él (Ruling 44): sin foto la celda no sale cerrada
                        CellOut frozen = shown.get(item.id());
                        if (frozen != null && frozen.closed()) {
                            if (!same && !shows(shown.get(item.id()), points, label)) problem = "block_closed";
                            else outcome = "SAME";
                        } else {
                            outcome = same ? "SAME" : "CHANGE";
                        }
                    }
                    if (problem != null) {
                        cellError = true;
                        results.add(new CellResult(item.id(), column, raw, "ERROR", problem));
                    } else {
                        String normalized = points != null ? points.toPlainString() : label;
                        results.add(new CellResult(item.id(), column, normalized, outcome, null));
                        if ("CHANGE".equals(outcome)) rowChanges.add(new Change(item.id(), person.id(), points, label));
                    }
                }
            }
            String outcome;
            if (!problems.isEmpty() || cellError) {
                outcome = "ERROR";
                errorRows++;
                results.replaceAll(c -> "ERROR".equals(c.outcome()) ? c : new CellResult(c.itemId(), c.column(), c.value(), "SKIPPED", null));
            } else if (!rowChanges.isEmpty()) {
                outcome = "CHANGES";
                changedRows++;
                changes.addAll(rowChanges);
            } else {
                outcome = "UNCHANGED";
            }
            rows.add(new RowResult(l.line(), personText(l.cells(), header), person == null ? null : person.id(), person == null ? null : name(person),
                    outcome, problems, results));
        }

        int changedCells = changes.size();
        if (apply) {
            if (errorRows == rows.size()) throw fileInvalid("no-valid-rows");
            changes.sort(Comparator.comparing(Change::itemId, PG_ORDER).thenComparing(Change::userId, PG_ORDER));
            changedCells = 0;
            for (Change c : changes) {
                if (cells.importCell(course, c.itemId(), c.userId(), c.points(), c.label())) changedCells++;
            }
        }
        return new ImportResult(apply, header.warnings(), rows, new Summary(rows.size(), errorRows, changedRows, changedCells));
    }

    /** ¿Es este el valor guardado de la celda? */
    private static boolean same(BookCell cell, BigDecimal points, String label) {
        if (cell == null) return false;
        if (points != null) return cell.points() != null && cell.points().compareTo(points) == 0;
        return label.equals(cell.label());
    }

    /** ¿Es este el valor que muestra la celda (la foto, en un bloque cerrado)? Cerrada sin entrega se muestra 0. */
    private static boolean shows(CellOut cell, BigDecimal points, String label) {
        if (cell == null) return false;
        if (points != null) {
            BigDecimal shown = "MISSED".equals(cell.state()) ? BigDecimal.ZERO : cell.points();
            return shown != null && shown.compareTo(points) == 0;
        }
        return label.equals(cell.label());
    }

    /**
     * Las columnas. La primera cabecera de cada dato de la persona (usuario, correo, nombre, cédula; en español o en inglés, sin
     * distinguir mayúsculas ni tildes) es de la persona aunque un ítem se llame igual: así las primeras columnas de la exportación nunca
     * se leen como notas. Las demás, por el nombre del ítem manual o cualitativo (sin distinguir mayúsculas, en NFC); el resto se ignora,
     * con aviso si es de una tarea, de un total, repetida, ambigua (dos ítems con ese nombre, o un ítem con el nombre de una columna de la
     * persona que no aparece otra vez en un archivo sin ninguna otra columna de ítem) o desconocida. Más de {@value #MAX_COLUMNS} columnas: 422 {@code too-many-columns}.
     */
    private Header header(List<String> cellsOfHeader, Model m, CourseBook book) {
        if (cellsOfHeader.size() > MAX_COLUMNS) throw fileInvalid("too-many-columns");
        Map<String, List<Itm>> gradable = new HashMap<>();
        for (Itm i : m.items) if (!i.isActivity()) gradable.computeIfAbsent(key(i.name()), k -> new ArrayList<>()).add(i);
        Set<String> tasks = new HashSet<>();
        for (ActivityColumn c : m.columns.values()) tasks.add(key(c.title()));
        Set<String> totals = new HashSet<>();
        for (Locale locale : List.of(ES, EN)) {
            for (Cat c : book.categories()) if (!c.isRoot()) totals.add(key(messages.get(locale, "gradebook.csv.category-total", c.name())));
            totals.add(key(messages.get(locale, "gradebook.csv.course-total")));
            totals.add(key(messages.get(locale, "gradebook.csv.equivalence")));
        }
        Map<String, Integer> identity = new HashMap<>();
        Map<Integer, UUID> items = new LinkedHashMap<>();
        List<Warning> warnings = new ArrayList<>();
        for (int i = 0; i < cellsOfHeader.size(); i++) {
            String title = nfc(unguard(cellsOfHeader.get(i).strip()));
            if (title.isEmpty()) continue;
            String kind = identityKind(fold(title));
            if (kind != null && !identity.containsKey(kind)) {
                identity.put(kind, i);
                continue;
            }
            List<Itm> match = gradable.getOrDefault(key(title), List.of());
            String reason = null;
            if (match.size() == 1) {
                if (items.containsValue(match.get(0).id())) reason = "duplicate_column";
                else items.put(i, match.get(0).id());
            } else if (match.size() > 1) {
                reason = "ambiguous_column";
            } else if (kind != null) {
                continue;                                       // otra vez un dato de la persona: sin aviso
            } else if (tasks.contains(key(title))) {
                reason = "activity_column";
            } else if (totals.contains(key(title))) {
                reason = "total_column";
            } else {
                reason = "unknown_column";
            }
            if (reason != null) warnings.add(new Warning(i + 1, title, reason));
        }
        // un ítem que se llama como una columna de la persona y no tiene otra columna: no se importa, se avisa. Solo si el archivo no trae
        // ninguna columna de ítem: con otras notas, esa columna es claramente el dato de la persona (la exportación siempre trae «Nombre»)
        // y avisar de un ítem que el archivo no trae sería ruido
        for (int pos : items.isEmpty() ? identity.values() : List.<Integer>of()) {
            String title = nfc(unguard(cellsOfHeader.get(pos).strip()));
            List<Itm> match = gradable.getOrDefault(key(title), List.of());
            if (!match.isEmpty() && match.stream().noneMatch(it -> items.containsValue(it.id()))) warnings.add(new Warning(pos + 1, title, "ambiguous_column"));
        }
        warnings.sort(Comparator.comparingInt(Warning::position));
        int username = identity.getOrDefault("username", -1);
        int email = identity.getOrDefault("email", -1);
        if (username < 0 && email < 0) throw fileInvalid("no-person-column");
        return new Header(username, email, items, warnings);
    }

    /** {@code username}, {@code email}, {@code name}, {@code national_id} o nulo, por la cabecera ya plegada. */
    private String identityKind(String folded) {
        if (USERNAME.contains(folded) || isMessage(folded, "gradebook.csv.username")) return "username";
        if (EMAIL.contains(folded)) return "email";
        if (NAME.contains(folded) || isMessage(folded, "gradebook.csv.name")) return "name";
        if (NATIONAL_ID.contains(folded) || isMessage(folded, "gradebook.csv.national-id")) return "national_id";
        return null;
    }

    private boolean isMessage(String folded, String code) {
        return folded.equals(fold(messages.get(ES, code))) || folded.equals(fold(messages.get(EN, code)));
    }

    private static String personText(List<String> cells, Header h) {
        if (cells == null) return null;
        String u = value(cells, h.username());
        return u != null ? u : value(cells, h.email());
    }

    private static String name(UserAccount a) { return a.displayName() == null || a.displayName().isBlank() ? a.username() : a.displayName(); }

    // ---- lectura del archivo

    /**
     * Cabecera y filas de datos; los límites y lo que no se puede leer, 422 {@code IMPORT_FILE_INVALID}. Un campo entre comillas puede
     * seguir en las líneas siguientes (RFC 4180, p. ej. un nombre exportado con un salto de línea), como mucho {@value #MAX_QUOTED_LINES}
     * líneas y {@value #MAX_QUOTED_CHARS} caracteres; si sus comillas no se cierran dentro de ese tope, solo su primera línea es una fila
     * con error y la lectura sigue en la siguiente (como la carga de usuarios). Así el coste es lineal en el tamaño del archivo.
     */
    static Parsed parse(byte[] content) {
        if (content != null && content.length > MAX_BYTES) throw fileInvalid("too-large");
        String text = decode(content == null ? new byte[0] : content);
        String[] lines = text.split("\r\n|\r|\n", -1);
        int h = 0;
        while (h < lines.length && lines[h].isBlank()) h++;
        if (h == lines.length) throw fileInvalid("no-header");
        char separator = countOutsideQuotes(lines[h], ';') > countOutsideQuotes(lines[h], ',') ? ';' : ',';
        Scan head = scan(lines, h, separator);
        if (!head.complete()) throw fileInvalid("no-header");
        List<Line> rows = new ArrayList<>();
        for (int i = head.next(); i < lines.length; ) {
            if (lines[i].isBlank()) {
                i++;
                continue;
            }
            Scan record = scan(lines, i, separator);
            List<String> cells = record.complete() ? record.cells() : null;
            int line = i + 1;
            i = record.complete() ? record.next() : i + 1;
            if (cells != null && cells.stream().allMatch(String::isBlank)) continue;
            rows.add(new Line(line, cells));
            if (rows.size() > MAX_ROWS) throw fileInvalid("too-many-rows");
        }
        return new Parsed(head.cells(), rows);
    }

    /** UTF-8 estricto (una secuencia inválida es error, no un «�»), sin el BOM inicial. */
    private static String decode(byte[] content) {
        int offset = content.length >= 3 && content[0] == (byte) 0xEF && content[1] == (byte) 0xBB && content[2] == (byte) 0xBF ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content, offset, content.length - offset)).toString();
        } catch (CharacterCodingException e) {
            throw fileInvalid("not-utf8");
        }
    }

    /** Un registro que empieza en {@code lines[start]}; {@code complete}: sus comillas se cerraron y {@code next} es la línea siguiente. */
    private record Scan(List<String> cells, boolean complete, int next) { }

    /**
     * Celdas con comillas y escape {@code ""}; una comilla en mitad de una celda sin comillas es texto. «Solo espacios hasta aquí» se
     * lleva en un booleano (no copiando la celda en cada comilla, que con 2 MiB de comillas sería cuadrático).
     */
    private static Scan scan(String[] lines, int start, char separator) {
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean blank = true;
        boolean quoted = false;
        boolean wasQuoted = false;
        int continued = 0;
        for (int k = start; k < lines.length; k++) {
            String line = lines[k];
            if (k > start) {
                if (k - start + 1 > MAX_QUOTED_LINES) break;
                cur.append('\n');
            }
            for (int i = 0; i < line.length(); i++) {
                if (k > start && ++continued > MAX_QUOTED_CHARS) return new Scan(null, false, lines.length);
                char ch = line.charAt(i);
                if (quoted) {
                    if (ch != '"') cur.append(ch);
                    else if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else quoted = false;
                } else if (ch == separator) {
                    cells.add(cur.toString());
                    cur.setLength(0);
                    blank = true;
                    wasQuoted = false;
                } else if (ch == '"' && !wasQuoted && blank) {
                    cur.setLength(0);                       // los espacios antes de la comilla de apertura no cuentan
                    quoted = true;
                    wasQuoted = true;
                } else {
                    cur.append(ch);
                    if (!Character.isWhitespace(ch)) blank = false;
                }
            }
            if (!quoted) {
                cells.add(cur.toString());
                return new Scan(cells, true, k + 1);
            }
        }
        return new Scan(null, false, lines.length);
    }

    private static long countOutsideQuotes(String s, char c) {
        long n = 0;
        boolean quoted = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"') quoted = !quoted;
            else if (ch == c && !quoted) n++;
        }
        return n;
    }

    /** La celda sin espacios a los lados ni la defensa de fórmulas de la exportación; nulo si está vacía o no existe. */
    private static String value(List<String> cells, int idx) {
        if (idx < 0 || idx >= cells.size()) return null;
        return clean(unguard(cells.get(idx).strip()));
    }

    /** Quita la {@code '} que la exportación pone delante de algo que parece una fórmula. */
    private static String unguard(String s) {
        return s.length() > 1 && s.charAt(0) == '\'' && "=+-@\t\r".indexOf(s.charAt(1)) >= 0 ? s.substring(1) : s;
    }

    private static String clean(String s) {
        if (s == null) return null;
        String t = s.strip();
        return t.isEmpty() ? null : t;
    }

    /** Clave del nombre de un ítem o de un total: en NFC, sin espacios a los lados, en minúsculas (las tildes cuentan). */
    private static String key(String s) { return s == null ? "" : nfc(s).strip().toLowerCase(Locale.ROOT); }

    /** NFC: «Lección» escrito con «o» + tilde combinada (macOS) es el mismo nombre. */
    private static String nfc(String s) { return Normalizer.normalize(s, Normalizer.Form.NFC); }

    private static boolean matches(Pattern p, String s) { return s != null && p.matcher(s).matches(); }

    /** Clave de una cabecera conocida: sin tildes, en minúsculas, con los espacios y guiones bajos como un espacio. */
    private static String fold(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s.strip(), Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[\\s_]+", " ");
    }

    /** 422 {@code IMPORT_FILE_INVALID} con su motivo ({@code import.file.<motivo>}), como la carga de usuarios. */
    public static DomainException fileInvalid(String reason) {
        return new DomainException(ErrorCode.IMPORT_FILE_INVALID, new DefaultMessageSourceResolvable(new String[]{"import.file." + reason}, reason))
                .withProperty("reason", reason);
    }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
