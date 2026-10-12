package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.forum.internal.ForumViews.PostView;
import cloud.aulasvirtuales.lms.forum.internal.ForumViews.TopicSummary;
import cloud.aulasvirtuales.lms.forum.internal.ModerationService;
import cloud.aulasvirtuales.lms.forum.internal.ModerationService.ReportPage;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Reportes, moderación y reactivación del foro (spec §6); controlador delgado como {@link ForumController}: el acceso al curso,
 * las capabilities ({@code forum:post}, {@code forum:moderate}, {@code forum:reopen}) y la regla de solo lectura se comprueban
 * en {@link ModerationService}.
 */
@RestController
@RequestMapping("/api/tenant/courses/{courseId}/forum")
@PreAuthorize("hasRole('USER')")
public class ForumModerationController {

    private final ModerationService moderation;

    public ForumModerationController(ModerationService moderation) { this.moderation = moderation; }

    /** 200 también si ya lo había reportado (idempotente). */
    @PostMapping({"/posts/{id}/report", ForumRoutes.SPACE + "/posts/{id}/report"})
    public void report(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id, @RequestBody ForumRequests.Report body) {
        moderation.report(ForumRoutes.ref(courseId, spaceId), id, body.reason());
    }

    @PostMapping({"/posts/{id}/hide", ForumRoutes.SPACE + "/posts/{id}/hide"})
    public PostView hide(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id) { return moderation.hide(ForumRoutes.ref(courseId, spaceId), id); }

    @PostMapping({"/posts/{id}/unhide", ForumRoutes.SPACE + "/posts/{id}/unhide"})
    public PostView unhide(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id) { return moderation.unhide(ForumRoutes.ref(courseId, spaceId), id); }

    @PutMapping({"/topics/{id}/pin", ForumRoutes.SPACE + "/topics/{id}/pin"})
    public TopicSummary pin(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id) { return moderation.pin(ForumRoutes.ref(courseId, spaceId), id, true); }

    @DeleteMapping({"/topics/{id}/pin", ForumRoutes.SPACE + "/topics/{id}/pin"})
    public TopicSummary unpin(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id) { return moderation.pin(ForumRoutes.ref(courseId, spaceId), id, false); }

    @PutMapping({"/topics/{id}/close", ForumRoutes.SPACE + "/topics/{id}/close"})
    public TopicSummary close(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id) { return moderation.close(ForumRoutes.ref(courseId, spaceId), id, true); }

    @DeleteMapping({"/topics/{id}/close", ForumRoutes.SPACE + "/topics/{id}/close"})
    public TopicSummary reopenTopic(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id) { return moderation.close(ForumRoutes.ref(courseId, spaceId), id, false); }

    @GetMapping({"/reports", ForumRoutes.SPACE + "/reports"})
    public ReportPage reports(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @RequestParam(required = false) String cursor,
                              @RequestParam(required = false) Integer limit) {
        return moderation.reports(ForumRoutes.ref(courseId, spaceId), cursor, limit);
    }

    @PostMapping({"/reports/{id}/resolve", ForumRoutes.SPACE + "/reports/{id}/resolve"})
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resolve(@PathVariable UUID courseId, @PathVariable(required = false) UUID spaceId, @PathVariable UUID id, @RequestBody ForumRequests.ResolveReport body) {
        moderation.resolve(ForumRoutes.ref(courseId, spaceId), id, body.resolution());
    }

    @PutMapping("/reopen")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reopen(@PathVariable UUID courseId) { moderation.setReopened(courseId, true); }

    @DeleteMapping("/reopen")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void closeSpace(@PathVariable UUID courseId) { moderation.setReopened(courseId, false); }
}
