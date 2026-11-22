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
 * The gradebook as CSV (spec front E §8, §9; Ruling 32): export the grid and import grades of manual and qualitative items with a
 * preview.
 *
 * *Export* ({@code assignment:grade} or {@code grades:viewall}): the same rows as the grid (any enrolment status, the viewer's
 * parallels, {@code group}), by name. Columns: user, name, national ID (cédula; only if some row has it), each item in gradebook
 * order, the total of each category, the course total and its equivalence. {@code official} (the default) leaves out what the student
 * does not see (inside a closed block, what they did not see at closing: Ruling 29) and uses the official totals; {@code full} is the
 * teacher's preview. Cells carry the item's points; totals carry the value on the course's effective scale; everything with 2 decimals
 * (half up) and a decimal comma, as a spreadsheet configured in Spanish opens it (which is why the separator is {@code ;}). «No grade»,
 * pending, submitted-ungraded and exempted are left empty (never 0); closed with no submission is 0. UTF-8 with BOM and formula
 * defence ({@link CsvWriter}).
 *
 * *Import* ({@code assignment:grade} and an editable course): UTF-8 (with or without BOM), at most {@value #MAX_BYTES} bytes and
 * {@value #MAX_ROWS} data rows (otherwise 422 {@code IMPORT_FILE_INVALID} with its {@code reason}). The header decides the separator
 * (like the user upload: {@code ;} if it has more {@code ;} than {@code ,} outside quotes); decimals with a point or a comma (if any
 * number in the file uses a decimal comma, «1.000» is a {@code not_a_number} error: it could be a thousand). The person is identified by
 * the «usuario» or «correo» column (case-insensitive); item columns by the item's name (case-insensitive, in NFC). A column of an
 * assignment, of a total or an unknown one is ignored with a warning; name and national ID are ignored without a warning. The labels of
 * a qualitative item are recognised case-insensitively (in NFC) and stored as the teacher wrote them.
 *
 * Rules (Ruling 32): a blank cell changes nothing (the import never deletes a grade); there are no versions (the last write wins); only
 * cells whose value changes are written, through {@link CellService#importCell} ({@code IMPORT} history and an event per real change). A
 * person who is not a student of the course or whom the importer does not see through their parallels is an error on their row, with
 * the same reason in both cases (like the grid's 404: it is not revealed who is in another parallel). A value that changes a cell of a
 * closed block is an error on that cell if the person has a snapshot of it; the same value they already have (or that their snapshot
 * shows) is not. Whoever has no snapshot (enrolled after the closing) is imported there as in an open block, as in the grid (Ruling 44).
 * As in the bulk user upload, a row with some problem is not applied as a whole while the others are; if no row is valid, 422
 * {@code no-valid-rows}. The preview writes nothing (read-only transaction). Locks: the shared root, then the item rows and then the
 * cells by (item, person), the uuids in Postgres order; between imports and with the grid (which takes a single item) the order is the
 * same.
 *
 * A quoted field may continue onto the following lines (RFC 4180, with a cap); a line whose quotes do not close within the cap is an
 * error on that row ({@code parse_error}).
 */
@Service
public class GradebookCsv {

    /** 2 MiB. */
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    /** Data rows (excluding the header and blank lines). */
    public static final int MAX_ROWS = 5000;

    private static final Locale ES = Locale.forLanguageTag("es");
    private static final Locale EN = Locale.forLanguageTag("en");
    private static final int MAX_SLUG = 40;
    private static final Pattern NUMBER = Pattern.compile("\\d{1,7}(?:[.,]\\d+)?");
    /** «1.000»: with a decimal comma in the file, a point followed by 3 digits is an ambiguous thousands separator. */
    private static final Pattern THOUSANDS = Pattern.compile("\\d{1,3}\\.\\d{3}");
    private static final Pattern COMMA_DECIMAL = Pattern.compile("\\d+,\\d+");
    /** uuid order as in Postgres ({@code ORDER BY id}): unsigned bytes, same as the lowercase text. */
    private static final Comparator<UUID> PG_ORDER = Comparator.comparing(UUID::toString);
    /** At most this many header columns (otherwise 422 {@code too-many-columns}). */
    public static final int MAX_COLUMNS = 1000;
    static final int MAX_QUOTED_LINES = 50;
    static final int MAX_QUOTED_CHARS = 64 * 1024;
    private static final Set<String> USERNAME = Set.of("usuario", "username", "user");
    private static final Set<String> EMAIL = Set.of("correo", "email", "e-mail", "correo electronico");
    private static final Set<String> NAME = Set.of("nombre", "name");
    private static final Set<String> NATIONAL_ID = Set.of("cedula", "documento", "document", "national id", "id number");

    public record Export(String filename, byte[] content) { }

    /** A header column that is not imported; {@code position} starts at 1. */
    public record Warning(int position, String column, String reason) { }

    /**
     * A non-empty cell of an item column. {@code value}: normalised ({@code 8.50}, the item's label) or as it came if it is an
     * error; {@code outcome}: CHANGE, SAME, ERROR, or SKIPPED (valid, but its row has a problem and is not applied).
     */
    public record CellResult(UUID itemId, String column, String value, String outcome, String problem) { }

    /**
     * A data row ({@code line}: the header is 1). {@code person}: the username or email as it came; {@code userId} and
     * {@code name} only if the person was found. {@code outcome}: ERROR (not applied), CHANGES or UNCHANGED.
     */
    public record RowResult(int line, String person, UUID userId, String name, String outcome, List<String> problems, List<CellResult> cells) { }

    /** {@code changedCells}: those that would change (preview) or those that were written (import). */
    public record Summary(int rows, int errorRows, int changedRows, int changedCells) { }

    public record ImportResult(boolean applied, List<Warning> warnings, List<RowResult> rows, Summary summary) { }

    record Parsed(List<String> header, List<Line> rows) { }

    /** Null {@code cells}: the line could not be read. */
    record Line(int line, List<String> cells) { }

    /** Columns in use: the username one, the email one (-1 if none) and each item column by position. */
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

    // ---- export

    /**
     * {@code view}: absent or {@code official}, or {@code full} (anything else ⇒ 422, after the permission check); {@code group}: as in the
     * grid. {@code grades:viewall} without grading also exports {@code full}: they already see all the columns and the preview in the
     * grid (Ruling 36).
     */
    @Transactional
    public Export export(UUID courseId, String view, String group) {
        Sheet sheet = reader.sheet(courseId, group);           // permission first (403), then the view (422)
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
     * Does the student see this column in their cell? Inside a closed block with their snapshot, what they saw at closing (Ruling 29,
     * like «Mis notas»): an assignment that was a draft at closing does not appear even if published later, and one that is hidden later
     * keeps its value. Outside a snapshot, what they see now.
     */
    private static boolean sees(Column col, CellOut cell) {
        return cell != null && cell.forStudentsAtClose() != null ? cell.forStudentsAtClose() : col.forStudents();
    }

    /** A column enters the official export if some row sees it (with no rows, if they see it now); whoever does not see it has it empty. */
    private static boolean shownToAnyone(Column col, List<SheetRow> rows) {
        if (rows.isEmpty()) return col.forStudents();
        return rows.stream().anyMatch(r -> sees(col, r.person().cells().get(col.ref())));
    }

    /** The cell's points; closed with no submission is 0; pending, submitted-ungraded and exempted are empty. */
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

    /** Safe file name: no accents, lowercase, only letters, digits and hyphens, length-capped. */
    static String slug(String text) {
        String s = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        if (s.length() > MAX_SLUG) s = s.substring(0, MAX_SLUG);
        s = s.replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "curso" : s;
    }

    // ---- import

    /** What the import would do, row by row and cell by cell. It writes nothing. */
    @Transactional(readOnly = true)
    public ImportResult preview(UUID courseId, byte[] csv) { return run(courseId, csv, false); }

    /** Applies the rows without problems (the others are skipped entirely); 422 {@code no-valid-rows} if none remain. */
    @Transactional
    public ImportResult apply(UUID courseId, byte[] csv) { return run(courseId, csv, true); }

    private ImportResult run(UUID courseId, byte[] content, boolean apply) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        if (!permissions.has(me, Capabilities.ASSIGNMENT_GRADE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        course.requireWritable();
        Parsed file = parse(content);
        Instant now = Instant.now();
        if (apply) structureStore.shareRoot(courseId);          // the root first; as when grading in the grid
        Model m = structure.readModel(course, now, apply);
        CourseBook book = new CourseBook(m);
        Header header = header(file.header(), m, book);
        // the item rows, shared and in Postgres id order (that of the uuid text; UUID's compareTo compares
        // signed): maximum and labels in force when validating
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

        // «1.000» with a decimal comma in the file is ambiguous (a thousand?): it is rejected instead of being read as 1.00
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
                    if (raw == null) continue;                      // blank: no change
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
                        // a closed block only blocks whoever has a snapshot of it (Ruling 44): without a snapshot the cell does not come out closed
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

    /** Is this the cell's stored value? */
    private static boolean same(BookCell cell, BigDecimal points, String label) {
        if (cell == null) return false;
        if (points != null) return cell.points() != null && cell.points().compareTo(points) == 0;
        return label.equals(cell.label());
    }

    /** Is this the value the cell shows (the snapshot, in a closed block)? Closed with no submission shows 0. */
    private static boolean shows(CellOut cell, BigDecimal points, String label) {
        if (cell == null) return false;
        if (points != null) {
            BigDecimal shown = "MISSED".equals(cell.state()) ? BigDecimal.ZERO : cell.points();
            return shown != null && shown.compareTo(points) == 0;
        }
        return label.equals(cell.label());
    }

    /**
     * The columns. The first header of each piece of person data (username, email, name, national ID; in Spanish or English, ignoring
     * case and accents) belongs to the person even if an item has the same name: this way the first columns of the export are never
     * read as grades. The others, by the name of the manual or qualitative item (case-insensitive, in NFC); the rest is ignored,
     * with a warning if it is an assignment, a total, repeated, ambiguous (two items with that name, or an item named like a person
     * column that does not appear again in a file with no other item column) or unknown. More than {@value #MAX_COLUMNS} columns: 422 {@code too-many-columns}.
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
                continue;                                       // person data again: no warning
            } else if (tasks.contains(key(title))) {
                reason = "activity_column";
            } else if (totals.contains(key(title))) {
                reason = "total_column";
            } else {
                reason = "unknown_column";
            }
            if (reason != null) warnings.add(new Warning(i + 1, title, reason));
        }
        // an item named like a person column with no other column: it is not imported, a warning is given. Only if the file has
        // no item column at all: with other grades, that column is clearly the person's data (the export always has «Nombre»)
        // and warning about an item the file does not carry would be noise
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

    /** {@code username}, {@code email}, {@code name}, {@code national_id} or null, by the already-folded header. */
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

    // ---- reading the file

    /**
     * Header and data rows; the limits and whatever cannot be read, 422 {@code IMPORT_FILE_INVALID}. A quoted field may
     * continue onto the following lines (RFC 4180, e.g. a name exported with a line break), at most {@value #MAX_QUOTED_LINES}
     * lines and {@value #MAX_QUOTED_CHARS} characters; if its quotes do not close within that cap, only its first line is an error
     * row and reading continues on the next one (like the user upload). This way the cost is linear in the file size.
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

    /** Strict UTF-8 (an invalid sequence is an error, not a «�»), without the leading BOM. */
    private static String decode(byte[] content) {
        int offset = content.length >= 3 && content[0] == (byte) 0xEF && content[1] == (byte) 0xBB && content[2] == (byte) 0xBF ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content, offset, content.length - offset)).toString();
        } catch (CharacterCodingException e) {
            throw fileInvalid("not-utf8");
        }
    }

    /** A record starting at {@code lines[start]}; {@code complete}: its quotes closed and {@code next} is the following line. */
    private record Scan(List<String> cells, boolean complete, int next) { }

    /**
     * Cells with quotes and the {@code ""} escape; a quote in the middle of an unquoted cell is text. «Only spaces so far» is
     * carried in a boolean (not by copying the cell at every quote, which with 2 MiB of quotes would be quadratic).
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
                    cur.setLength(0);                       // the spaces before the opening quote do not count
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

    /** The cell without surrounding spaces or the export's formula defence; null if it is empty or does not exist. */
    private static String value(List<String> cells, int idx) {
        if (idx < 0 || idx >= cells.size()) return null;
        return clean(unguard(cells.get(idx).strip()));
    }

    /** Removes the {@code '} that the export puts in front of anything that looks like a formula. */
    private static String unguard(String s) {
        return s.length() > 1 && s.charAt(0) == '\'' && "=+-@\t\r".indexOf(s.charAt(1)) >= 0 ? s.substring(1) : s;
    }

    private static String clean(String s) {
        if (s == null) return null;
        String t = s.strip();
        return t.isEmpty() ? null : t;
    }

    /** Key of an item or total name: in NFC, without surrounding spaces, lowercase (accents count). */
    private static String key(String s) { return s == null ? "" : nfc(s).strip().toLowerCase(Locale.ROOT); }

    /** NFC: «Lección» written with «o» + a combining accent (macOS) is the same name. */
    private static String nfc(String s) { return Normalizer.normalize(s, Normalizer.Form.NFC); }

    private static boolean matches(Pattern p, String s) { return s != null && p.matcher(s).matches(); }

    /** Key of a known header: no accents, lowercase, with spaces and underscores treated as a single space. */
    private static String fold(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s.strip(), Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[\\s_]+", " ");
    }

    /** 422 {@code IMPORT_FILE_INVALID} with its reason ({@code import.file.REASON}), like the user upload. */
    public static DomainException fileInvalid(String reason) {
        return new DomainException(ErrorCode.IMPORT_FILE_INVALID, new DefaultMessageSourceResolvable(new String[]{"import.file." + reason}, reason))
                .withProperty("reason", reason);
    }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
