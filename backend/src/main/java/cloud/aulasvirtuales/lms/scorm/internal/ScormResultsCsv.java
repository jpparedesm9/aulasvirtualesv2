package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.scorm.internal.ScormAccess.Ctx;
import cloud.aulasvirtuales.lms.scorm.internal.ScormReportService.PersonRow;
import cloud.aulasvirtuales.lms.scorm.internal.ScormReportService.Roster;
import cloud.aulasvirtuales.lms.shared.csv.CsvWriter;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * El informe de una actividad SCORM en CSV (spec §8; {@code assignment:grade}, por paralelo), con el formato del CSV del calificador y
 * el de los cuestionarios: UTF-8 con BOM, separador {@code ;}, coma decimal (2 decimales, mitad hacia arriba) y defensa contra fórmulas
 * ({@link CsvWriter}). Una fila por estudiante visible, por nombre: {@code Nombre;Correo;Paralelo;Estado;Intentos;Nota;Tiempo total
 * (min);Última actividad}. Los paralelos van separados por coma (la celda se entrecomilla); la fecha, {@code yyyy-MM-dd HH:mm} en la
 * zona de la plataforma ({@code app.certificate.zone}). El archivo se llama {@code scorm-<título>-<yyyyMMdd>.csv}.
 */
@Service
public class ScormResultsCsv {

    /** El archivo: nombre y contenido. */
    public record Export(String filename, byte[] content) { }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);

    private final ScormAccess access;
    private final ScormReportService report;
    private final Materials materials;
    private final Messages messages;
    private final ZoneId zone;

    ScormResultsCsv(ScormAccess access, ScormReportService report, Materials materials, Messages messages,
                    @Value("${app.certificate.zone:America/Guayaquil}") String zone) {
        this.access = access;
        this.report = report;
        this.materials = materials;
        this.messages = messages;
        this.zone = ZoneId.of(zone);
    }

    /** {@code group}: ausente, {@code none} o un paralelo, como la tabla de personas. */
    @Transactional(readOnly = true)
    public Export export(UUID courseId, UUID itemId, String group) {
        Ctx ctx = access.requireGrade(courseId);
        Roster roster = report.roster(ctx, itemId, CourseGroups.parseGroup(group));
        CsvWriter csv = new CsvWriter(';').row(List.of(messages.get("scorm.csv.name"), messages.get("scorm.csv.email"),
                messages.get("scorm.csv.group"), messages.get("scorm.csv.state"), messages.get("scorm.csv.attempts"),
                messages.get("scorm.csv.grade"), messages.get("scorm.csv.time"), messages.get("scorm.csv.last-activity")));
        for (ScormReportService.Entry e : roster.people()) {
            PersonRow p = e.row();
            csv.row(java.util.Arrays.asList(p.name(), p.email(), String.join(", ", p.groups()), messages.get("scorm.csv.state." + p.state()),
                    String.valueOf(p.attempts()), p.grade() == null ? null : decimal(p.grade()),
                    decimal(BigDecimal.valueOf(p.totalSeconds()).divide(SIXTY, 2, RoundingMode.HALF_UP)),
                    p.lastActivityAt() == null ? null : DATE.format(p.lastActivityAt().atZone(zone))));
        }
        String title = materials.activityItem(courseId, itemId, ItemKind.SCORM).map(ActivityItemView::title).orElse("");
        return new Export("scorm-" + slug(title) + "-" + DAY.format(Instant.now().atZone(zone)) + ".csv", csv.toBytes());
    }

    private static String decimal(BigDecimal v) { return v.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ','); }

    /** El título sin acentos, en minúsculas y con guiones; «actividad» si no queda nada. */
    private static String slug(String title) {
        String s = Normalizer.normalize(title, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (s.length() > 60) s = s.substring(0, 60).replaceAll("-+$", "");
        return s.isEmpty() ? "actividad" : s;
    }
}
