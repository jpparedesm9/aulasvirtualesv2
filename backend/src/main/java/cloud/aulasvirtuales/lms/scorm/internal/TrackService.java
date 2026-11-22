package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.ProgressRecorder;
import cloud.aulasvirtuales.lms.scorm.ScormAttemptFinished;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.PackageRow;
import cloud.aulasvirtuales.lms.scorm.internal.PackageStore.ScoRow;
import cloud.aulasvirtuales.lms.scorm.internal.ScormAccess.Ctx;
import cloud.aulasvirtuales.lms.scorm.internal.ScormActivityStore.Config;
import cloud.aulasvirtuales.lms.scorm.internal.ScormAttemptStore.AttemptRow;
import cloud.aulasvirtuales.lms.scorm.internal.TrackStore.TrackRow;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScoKind;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScormVersion;
import cloud.aulasvirtuales.lms.scorm.internal.track.CmiNormalizer;
import cloud.aulasvirtuales.lms.scorm.internal.track.CmiTime;
import cloud.aulasvirtuales.lms.scorm.internal.track.LaunchMode;
import cloud.aulasvirtuales.lms.scorm.internal.track.LmsElements;
import cloud.aulasvirtuales.lms.scorm.internal.track.Normalized;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring;
import cloud.aulasvirtuales.lms.scorm.internal.track.ScormScoring.AttemptTracks;
import cloud.aulasvirtuales.lms.scorm.internal.track.Thresholds;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: TrackService
 *
 * El guardado de un módulo por {@code commit} (spec §6), en una transacción, con estos pasos en orden:
 *
 * - Bloquea el intento ({@code FOR UPDATE}, serializa los guardados); de otra persona o de otro ítem, 404; el ítem tiene que seguir
 *   vivo (publicado y visible para los estudiantes, como al lanzar): si se ocultó o se borró, 404.
 * - Terminado y abierto después en revisión ({@code finished_at < last_launch_at}): 409 {@code SCORM_ATTEMPT_FINISHED}.
 * - Fuera de la ventana: 409 {@code SCORM_NOT_OPEN}; curso de solo lectura: 409 {@code COURSE_READ_ONLY}.
 * - Un módulo que no es un {@code SCO} del paquete del intento, o un paquete de otra actividad: 404.
 * - Un {@code seq} menor o igual al guardado: 409 {@code SCORM_STALE_COMMIT} con {@code {seq, cmi}} del servidor (el CMI de
 *   lanzamiento, listo para recargar el módulo).
 * - Sin los elementos que gestiona la plataforma ({@link LmsElements#accepted}), se fusiona en el {@code cmi} y se miden los topes:
 *   {@code suspend_data} de 64 KiB en UTF-8 y el {@code cmi} de 256 KiB en JSON compacto (422 {@code VALIDATION}).
 * - Se normaliza; la sesión es la que trae este guardado en {@code session_time} (si es legible; si no, la pendiente guardada) y
 *   con {@code terminate} pasa al total. {@code session_time} no se guarda en el {@code cmi} (es de solo escritura): así una
 *   sesión ya sumada nunca se vuelve a contar.
 * - {@code ScormGradeChanged} si la nota cambió y, si el intento queda terminado, {@link ScormAttemptFinished} y, con
 *   {@code ALL_SCOS}, el ítem hecho.
 */
@Service
public class TrackService {

    /**
     * Constant: MAX_CMI_BYTES
     *
     * Tope del {@code cmi} fusionado, en bytes de su JSON compacto (la base tiene un respaldo más holgado).
     */
    static final int MAX_CMI_BYTES = 262_144;
    /**
     * Constant: MAX_SUSPEND_DATA_BYTES
     *
     * Tope de {@code cmi.suspend_data}, en bytes UTF-8.
     */
    static final int MAX_SUSPEND_DATA_BYTES = 65_536;
    static final String SUSPEND_DATA = "cmi.suspend_data";

    /**
     * Class: CommitResult
     *
     * Lo que responde un guardado: su {@code seq}, si el intento está terminado y la nota de la actividad (si hay).
     */
    public record CommitResult(int seq, boolean attemptFinished, @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal grade) { }

    /** El cuerpo ya validado. */
    private record Commit(int seq, Map<String, String> changes, boolean terminate) { }

    private final ScormAccess access;
    private final Materials materials;
    private final ScormActivityStore activities;
    private final PackageStore packages;
    private final ScormAttemptStore attempts;
    private final TrackStore tracks;
    private final ScormGradeUpdates grades;
    private final LaunchService launches;
    private final ProgressRecorder progress;
    private final ApplicationEventPublisher events;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    TrackService(ScormAccess access, Materials materials, ScormActivityStore activities, PackageStore packages, ScormAttemptStore attempts,
                 TrackStore tracks, ScormGradeUpdates grades, LaunchService launches, ProgressRecorder progress, ApplicationEventPublisher events,
                 ObjectMapper json, PlatformTransactionManager txManager) {
        this.access = access;
        this.materials = materials;
        this.activities = activities;
        this.packages = packages;
        this.attempts = attempts;
        this.tracks = tracks;
        this.grades = grades;
        this.launches = launches;
        this.progress = progress;
        this.events = events;
        this.json = json;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: commit
     *
     * Guarda el seguimiento de un módulo del intento de la persona autenticada, siguiendo los pasos descritos en la clase. Toda la
     * operación ocurre en una transacción que bloquea la fila del intento.
     *
     * Parameters:
     *
     *    courseId  - Curso de la actividad.
     *    itemId    - Actividad SCORM.
     *    attemptId - Intento de quien guarda.
     *    scoId     - Módulo ({@code SCO}) que reporta.
     *    body      - Cuerpo con {@code seq}, los cambios del {@code cmi} y si el módulo terminó la sesión.
     *
     * Returns:
     *
     *    El {@code seq} aceptado, si el intento quedó terminado y la nota vigente de la actividad (si hay).
     *
     * Throws:
     *
     *    DomainException 404 si el intento, la actividad o el módulo no corresponden; 409 SCORM_ATTEMPT_FINISHED, SCORM_NOT_OPEN,
     *    COURSE_READ_ONLY o SCORM_STALE_COMMIT; 422 VALIDATION si se superan los topes.
     */
    public CommitResult commit(UUID courseId, UUID itemId, UUID attemptId, UUID scoId, JsonNode body) {
        Commit in = parse(body);
        return tx.execute(s -> {
            UUID me = AuthenticatedPrincipal.current().userId();
            AttemptRow a = attempts.findForUpdate(attemptId).filter(x -> x.userId().equals(me) && x.itemId().equals(itemId))
                    .orElseThrow(ScormInput::notFound);
            Config c = activities.find(itemId).filter(x -> x.courseId().equals(courseId)).orElseThrow(ScormInput::notFound);
            Ctx ctx = access.requireLearner(courseId);
            Instant now = LaunchService.now();
            materials.liveActivityItem(courseId, itemId, now, ItemKind.SCORM).orElseThrow(ScormInput::notFound);
            if (a.finished() && a.lastLaunchAt() != null && a.finishedAt().isBefore(a.lastLaunchAt())) {
                throw new DomainException(ErrorCode.SCORM_ATTEMPT_FINISHED);
            }
            if (ScormRules.window(c.openAt(), c.closeAt(), now) != ScormRules.Window.OPEN) throw new DomainException(ErrorCode.SCORM_NOT_OPEN);
            ctx.course().requireWritable();
            ScoRow sco = packages.sco(scoId).filter(x -> x.packageId().equals(a.packageId()) && x.kind() == ScoKind.SCO)
                    .orElseThrow(ScormInput::notFound);
            PackageRow p = packages.find(a.packageId()).filter(x -> x.itemId().equals(itemId)).orElseThrow(ScormInput::notFound);

            Optional<TrackRow> track = tracks.find(a.id(), sco.id());
            int storedSeq = track.map(TrackRow::seq).orElse(0);
            if (in.seq() <= storedSeq) {
                Map<String, String> cmi = launches.launchCmi(p, sco, track.orElse(null), me, launches.learnerName(me), LaunchMode.NORMAL);
                throw new DomainException(ErrorCode.SCORM_STALE_COMMIT).withProperty("seq", storedSeq).withProperty("cmi", cmi);
            }
            Map<String, String> accepted = LmsElements.accepted(p.version(), in.changes());
            Map<String, String> merged = new LinkedHashMap<>(track.map(TrackRow::cmi).orElse(Map.of()));
            merged.putAll(accepted);
            // session_time es de solo escritura y vale para la sesión en curso: se toma de ESTE guardado y no se guarda en el cmi (si se
            // guardara, el valor de una sesión ya sumada al total se volvería a leer en la siguiente y se contaría dos veces).
            String sessionKey = sessionKey(p.version());
            long reported = CmiTime.parse(p.version(), accepted.get(sessionKey));
            merged.remove(sessionKey);
            String cmiJson = measured(merged);

            Normalized n = CmiNormalizer.normalize(p.version(), merged,
                    new Thresholds(sco.masteryScore(), sco.completionThreshold(), sco.scaledPassingScore()));
            long session = reported >= 0 ? reported : track.map(TrackRow::sessionSeconds).orElse(0L);
            long total = track.map(TrackRow::totalSeconds).orElse(0L);
            if (in.terminate()) {
                total = TrackStore.plus(total, session);
                session = 0;
            }
            Optional<BigDecimal> before = grades.current(c, me);
            tracks.save(a.id(), sco.id(), n, total, session, cmiJson, in.seq(), now);
            attempts.touched(a.id(), now);

            List<AttemptTracks> mine = attempts.attemptsWithTracks(itemId, me);
            grades.publishIfChanged(c, me, before, mine, now);
            boolean finished = a.finished();
            if (!finished) {
                AttemptTracks self = mine.stream().filter(x -> a.id().equals(x.id())).findFirst().orElseThrow();
                if (ScormScoring.finished(self.scos()) && attempts.finish(a.id(), now)) {
                    finished = true;
                    events.publishEvent(new ScormAttemptFinished(courseId, itemId, me, a.id(), now));
                    if (c.completion() == CompletionRule.ALL_SCOS) progress.activityParticipated(me, courseId, itemId);
                }
            }
            BigDecimal grade = ScormScoring.grade(c.scoreMethod(), c.attemptMethod(), c.maxPoints(), mine).orElse(null);
            return new CommitResult(in.seq(), finished, grade);
        });
    }

    /** El elemento del tiempo de la sesión en curso según la versión. */
    static String sessionKey(ScormVersion v) {
        return v == ScormVersion.V12 ? "cmi.core.session_time" : "cmi.session_time";
    }

    /** El {@code cmi} en JSON compacto si cabe; si no, 422 con {@code suspend_data} y/o {@code cmi} {@code tooLarge}. */
    private String measured(Map<String, String> merged) {
        ScormInput in = new ScormInput(null);
        String suspend = merged.get(SUSPEND_DATA);
        if (suspend != null && suspend.getBytes(StandardCharsets.UTF_8).length > MAX_SUSPEND_DATA_BYTES) in.error("suspend_data", "tooLarge");
        byte[] compact = json.writeValueAsBytes(merged);
        if (compact.length > MAX_CMI_BYTES) in.error("cmi", "tooLarge");
        in.throwIfInvalid();
        return new String(compact, StandardCharsets.UTF_8);
    }

    /**
     * {@code {seq, changes, terminate?}}: {@code seq} entero ≥ 1; {@code changes} un objeto de textos (un {@code null} se ignora);
     * {@code terminate} booleano. Los textos se sanean para {@code jsonb}: sin {@code U+0000} y sin sustitutos sueltos (pasan a
     * {@code U+FFFD}).
     */
    private static Commit parse(JsonNode body) {
        ScormInput in = new ScormInput(body);
        if (in.requireObject("body")) {
            if (!in.present("seq")) in.error("seq", "required");
            if (!in.present("changes")) in.error("changes", "required");
        }
        Integer seq = in.integer("seq", 1, Integer.MAX_VALUE);
        JsonNode changes = in.object("changes");
        Boolean terminate = in.bool("terminate");
        Map<String, String> out = new LinkedHashMap<>();
        if (changes != null) {
            for (Map.Entry<String, JsonNode> e : changes.properties()) {
                JsonNode v = e.getValue();
                if (v.isNull()) continue;
                if (!v.isString()) {
                    in.error("changes", "invalid");
                    break;
                }
                out.put(e.getKey(), clean(v.asString()));
            }
        }
        in.throwIfInvalid();
        return new Commit(seq, out, Boolean.TRUE.equals(terminate));
    }

    /** Sin {@code U+0000} (que {@code jsonb} no admite) y con cada sustituto suelto como {@code U+FFFD}. */
    static String clean(String s) {
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean pair = Character.isHighSurrogate(ch) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1));
            if (pair) {
                if (out != null) out.append(ch).append(s.charAt(i + 1));
                i++;
                continue;
            }
            boolean bad = ch == '\u0000' || Character.isSurrogate(ch);
            if (bad && out == null) out = new StringBuilder(s.length()).append(s, 0, i);
            if (out != null && ch != '\u0000') out.append(bad ? '�' : ch);
        }
        return out == null ? s : out.toString();
    }
}
