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
 * Saving a module via {@code commit} (spec §6), in one transaction, with these steps in order:
 *
 * - Locks the attempt ({@code FOR UPDATE}, serializes saves); another person's or another item's, 404; the item must still be
 *   alive (published and visible to students, as when launching): if it was hidden or deleted, 404.
 * - Finished and opened afterwards for review ({@code finished_at < last_launch_at}): 409 {@code SCORM_ATTEMPT_FINISHED}.
 * - Outside the window: 409 {@code SCORM_NOT_OPEN}; read-only course: 409 {@code COURSE_READ_ONLY}.
 * - A module that is not an {@code SCO} of the attempt's package, or a package of another activity: 404.
 * - A {@code seq} less than or equal to the saved one: 409 {@code SCORM_STALE_COMMIT} with the server's {@code {seq, cmi}} (the launch
 *   CMI, ready to reload the module).
 * - Without the elements the platform manages ({@link LmsElements#accepted}), it is merged into the {@code cmi} and the caps are measured:
 *   {@code suspend_data} of 64 KiB in UTF-8 and the {@code cmi} of 256 KiB in compact JSON (422 {@code VALIDATION}).
 * - It is normalized; the session is the one this save brings in {@code session_time} (if readable; otherwise, the saved pending one) and
 *   with {@code terminate} it goes into the total. {@code session_time} is not stored in the {@code cmi} (it is write-only): this way an
 *   already-added session is never counted again.
 * - {@code ScormGradeChanged} if the grade changed and, if the attempt ends up finished, {@link ScormAttemptFinished} and, with
 *   {@code ALL_SCOS}, the item done.
 */
@Service
public class TrackService {

    /**
     * Constant: MAX_CMI_BYTES
     *
     * Cap of the merged {@code cmi}, in bytes of its compact JSON (the database has a more generous backstop).
     */
    static final int MAX_CMI_BYTES = 262_144;
    /**
     * Constant: MAX_SUSPEND_DATA_BYTES
     *
     * Cap of {@code cmi.suspend_data}, in UTF-8 bytes.
     */
    static final int MAX_SUSPEND_DATA_BYTES = 65_536;
    static final String SUSPEND_DATA = "cmi.suspend_data";

    /**
     * Class: CommitResult
     *
     * What a save responds with: its {@code seq}, whether the attempt is finished and the activity's grade (if any).
     */
    public record CommitResult(int seq, boolean attemptFinished, @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal grade) { }

    /** The already-validated body. */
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
     * Saves a module's tracking for the authenticated person's attempt, following the steps described in the class. The whole
     * operation happens in one transaction that locks the attempt's row.
     *
     * Parameters:
     *
     *    courseId  - Course of the activity.
     *    itemId    - SCORM activity.
     *    attemptId - Attempt of whoever saves.
     *    scoId     - Module ({@code SCO}) that reports.
     *    body      - Body with the {@code seq}, the {@code cmi} changes and whether the module ended the session.
     *
     * Returns:
     *
     *    The accepted {@code seq}, whether the attempt ended up finished and the activity's current grade (if any).
     *
     * Throws:
     *
     *    DomainException 404 if the attempt, activity or module do not match; 409 SCORM_ATTEMPT_FINISHED, SCORM_NOT_OPEN,
     *    COURSE_READ_ONLY or SCORM_STALE_COMMIT; 422 VALIDATION if the caps are exceeded.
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
            // session_time is write-only and applies to the current session: it is taken from THIS save and is not stored in the cmi (if it
            // were stored, the value of a session already added to the total would be read again in the next one and counted twice).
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

    /** The current session's time element according to the version. */
    static String sessionKey(ScormVersion v) {
        return v == ScormVersion.V12 ? "cmi.core.session_time" : "cmi.session_time";
    }

    /** The {@code cmi} in compact JSON if it fits; otherwise, 422 with {@code suspend_data} and/or {@code cmi} {@code tooLarge}. */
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
     * {@code {seq, changes, terminate?}}: {@code seq} an integer ≥ 1; {@code changes} an object of texts (a {@code null} is ignored);
     * {@code terminate} a boolean. The texts are sanitized for {@code jsonb}: no {@code U+0000} and no lone surrogates (they become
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

    /** Without {@code U+0000} (which {@code jsonb} does not accept) and with each lone surrogate as {@code U+FFFD}. */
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
