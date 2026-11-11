package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.forum.internal.ActivityStore.Policy;
import cloud.aulasvirtuales.lms.forum.internal.ActivityViews.ActivityView;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemBlock;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Actividades del foro (spec §5–§6): crear, leer por ítem y editar. Crear es UNA transacción: ítem FORUM del material (borrador),
 * espacio {@code ACTIVITY}, configuración y, para {@code SINGLE_DEBATE} y {@code RESPOND_FIRST}, el tema semilla (título = título
 * del ítem, raíz = consigna, autor = el docente); cualquier fallo no deja nada. Leer y editar pasan por {@link ForumAccess} (la
 * visibilidad del ítem decide: si no se ve, 404 sin revelar la consigna); editar exige además {@code course:update} (403). Crear y
 * editar en un curso de solo lectura (periodo cerrado) responden 409 {@code COURSE_READ_ONLY}, siempre después del permiso.
 */
@Service
public class ActivityService {

    /** Categoría del tema semilla (el CHECK de forum_topic exige una de las del muro). */
    static final String SEED_CATEGORY = "GENERAL";

    private final ForumAccess access;
    private final Courses courses;
    private final Materials materials;
    private final SpaceStore spaces;
    private final ActivityStore activities;
    private final TopicStore topics;
    private final PostStore posts;
    private final AttachmentStore attachments;
    private final Assets assets;
    private final ActivityViews views;
    private final ForumClock clock;

    ActivityService(ForumAccess access, Courses courses, Materials materials, SpaceStore spaces, ActivityStore activities, TopicStore topics,
                    PostStore posts, AttachmentStore attachments, Assets assets, ActivityViews views, ForumClock clock) {
        this.access = access;
        this.courses = courses;
        this.materials = materials;
        this.spaces = spaces;
        this.activities = activities;
        this.topics = topics;
        this.posts = posts;
        this.attachments = attachments;
        this.assets = assets;
        this.views = views;
        this.clock = clock;
    }

    /**
     * Crea la actividad. Curso inexistente ⇒ 404; sin {@code course:update} ⇒ 403; sección que no es del curso ⇒ 404; título,
     * consigna, política o fechas inválidos ⇒ 422. Todo se valida antes de escribir y todo se escribe en esta transacción. El ítem va al
     * apartado {@code block} de la unidad (nulo ⇒ ACTIVITIES).
     */
    @Transactional
    public ActivityView create(UUID courseId, UUID sectionId, String title, String prompt, String policy, Boolean acceptAnswers,
                               Instant dueAt, Instant closeAt, ItemBlock block) {
        CourseView course = courses.require(courseId);
        if (!materials.canEdit(courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
        course.requireWritable();
        if (sectionId == null) throw new DomainException(ErrorCode.VALIDATION);
        String cleanTitle = ForumMarkdownValidator.requireTitle(title);
        String cleanPrompt = ForumMarkdownValidator.requireBody(prompt);
        Policy p = Policy.parse(policy);
        requireDates(dueAt, closeAt);
        UUID me = AuthenticatedPrincipal.current().userId();

        UUID itemId = materials.createActivityItem(courseId, sectionId, cleanTitle, ItemKind.FORUM, block);
        UUID spaceId = spaces.createActivity(courseId);
        activities.insert(spaceId, itemId, cleanPrompt, p, Boolean.TRUE.equals(acceptAnswers), dueAt, closeAt, clock.now());
        if (p.seeded()) createSeed(spaceId, cleanTitle, cleanPrompt, me);
        return view(access.requireView(courseId, spaceId), activities.findBySpace(spaceId).orElseThrow());
    }

    /** La actividad del ítem en este curso; 404 si no existe, es de otro curso o quien pregunta no la ve. */
    @Transactional(readOnly = true)
    public ActivityView byItem(UUID courseId, UUID itemId) {
        ActivityStore.Row row = activities.findByItem(itemId).filter(r -> r.courseId().equals(courseId)).orElseThrow(ActivityService::notFound);
        return view(access.requireView(courseId, row.spaceId()), row);
    }

    /**
     * Edita la actividad. Nulos = sin cambio en {@code title}, {@code prompt}, {@code acceptAnswers} y {@code policy}; las fechas
     * se reemplazan siempre (nula = sin fecha). Cambiar la política con mensajes en el espacio (aparte de la consigna del tema
     * semilla) ⇒ 409 {@code FORUM_POLICY}; sin mensajes se permite y el tema semilla se crea o se borra según la política nueva.
     * El título se aplica al ítem del material y al tema semilla; la consigna, a la raíz del tema semilla solo si cambió.
     */
    @Transactional
    public ActivityView update(UUID courseId, UUID spaceId, String title, String prompt, Boolean acceptAnswers, Instant dueAt,
                               Instant closeAt, String policy) {
        ForumAccess.Ctx ctx = access.requireView(courseId, spaceId);
        ActivityStore.Row current = activities.findBySpace(ctx.space().id()).orElseThrow(ActivityService::notFound);   // el muro no es una actividad
        if (!materials.canEdit(courseId)) throw new DomainException(ErrorCode.FORBIDDEN);
        ctx.course().requireWritable();   // también cuando solo cambian fechas o política (no pasan por el material)
        String cleanTitle = title == null ? null : ForumMarkdownValidator.requireTitle(title);
        String cleanPrompt = prompt == null ? null : ForumMarkdownValidator.requireBody(prompt);
        Policy requested = policy == null ? null : Policy.parse(policy);
        requireDates(dueAt, closeAt);

        // Orden de bloqueos = el del borrado del ítem (material → forum_activity → forum_space): renombrar toma el bloqueo del
        // material ANTES de bloquear la fila de la actividad, así una edición y un borrado simultáneos no se interbloquean.
        if (cleanTitle != null) materials.renameActivityItem(courseId, current.itemId(), cleanTitle);
        ActivityStore.Row row = activities.findBySpaceForUpdate(ctx.space().id()).orElseThrow(ActivityService::notFound);
        Policy newPolicy = requested == null ? row.policy() : requested;
        String newPrompt = cleanPrompt == null ? row.prompt() : cleanPrompt;
        String itemTitle = cleanTitle != null ? cleanTitle : item(courseId, row.itemId()).title();

        boolean seedCreated = false;
        if (newPolicy != row.policy()) seedCreated = changePolicy(ctx, newPolicy, itemTitle, newPrompt);
        // El diálogo envía siempre título y consigna: la raíz semilla solo se reescribe (y queda «editada») si la consigna cambió.
        // Renombrar no deja marca, así que el título se reaplica siempre (vuelve a alinear un ítem renombrado desde el material).
        boolean promptChanged = cleanPrompt != null && !cleanPrompt.equals(row.prompt());
        if (!seedCreated && (cleanTitle != null || promptChanged)) {
            activities.seedForUpdate(row.spaceId()).ifPresent(seed -> {
                if (cleanTitle != null) topics.rename(seed.topicId(), seedTitle(itemTitle));
                if (promptChanged) posts.updateBody(seed.rootPostId(), cleanPrompt);
            });
        }
        activities.update(row.spaceId(), newPrompt, newPolicy, acceptAnswers == null ? row.acceptAnswers() : acceptAnswers, dueAt, closeAt,
                clock.now());
        return view(ctx, activities.findBySpace(row.spaceId()).orElseThrow());
    }

    /**
     * Cambia la política de un espacio sin mensajes. Bloquea el espacio (frena temas nuevos) y el tema semilla (frena respuestas)
     * antes de comprobar que no hay mensajes. Devuelve si creó el tema semilla.
     */
    private boolean changePolicy(ForumAccess.Ctx ctx, Policy newPolicy, String title, String prompt) {
        UUID spaceId = ctx.space().id();
        activities.lockSpace(spaceId);
        Optional<ActivityStore.Seed> seed = activities.seedForUpdate(spaceId);
        if (activities.hasPosts(spaceId)) throw new DomainException(ErrorCode.FORUM_POLICY);
        if (newPolicy.seeded() && seed.isEmpty()) {
            createSeed(spaceId, seedTitle(title), prompt, ctx.userId());
            return true;
        }
        if (!newPolicy.seeded() && seed.isPresent()) {
            UUID topicId = seed.get().topicId();
            List<UUID> files = attachments.assetIdsOfTopic(topicId);
            topics.delete(topicId);
            for (UUID assetId : files) assets.delete(assetId);
        }
        return false;
    }

    /** Tema semilla por los mismos stores que un tema normal (raíz en profundidad 0; última actividad = su autor). */
    private void createSeed(UUID spaceId, String title, String prompt, UUID authorId) {
        UUID topicId = UUID.randomUUID();
        topics.insert(topicId, spaceId, SEED_CATEGORY, title, authorId, true);
        posts.insert(UUID.randomUUID(), topicId, null, 0, authorId, prompt);
    }

    private ActivityView view(ForumAccess.Ctx ctx, ActivityStore.Row row) {
        ActivityItemView item = item(ctx.course().id(), row.itemId());
        return views.of(ctx, row, item, activities.participation(row.spaceId(), ctx.userId()));
    }

    /** El ítem del material; quien llama ya pasó {@link ForumAccess} (que exige poder ver el ítem), así que no lanza. */
    private ActivityItemView item(UUID courseId, UUID itemId) {
        return materials.activityItem(courseId, itemId).orElseThrow(ActivityService::notFound);
    }

    /**
     * Título del tema semilla a partir del título del ítem. El material admite títulos más largos (255) y sin la regla de controles
     * del foro (el ítem puede renombrarse por sus rutas): se normaliza en vez de fallar.
     */
    static String seedTitle(String itemTitle) {
        StringBuilder out = new StringBuilder();
        itemTitle.strip().codePoints().map(c -> Character.isISOControl(c) ? ' ' : c).forEach(out::appendCodePoint);
        String clean = out.toString().strip();
        if (clean.length() > ForumMarkdownValidator.MAX_TITLE_LENGTH) {
            int end = ForumMarkdownValidator.MAX_TITLE_LENGTH;
            if (Character.isHighSurrogate(clean.charAt(end - 1))) end--;        // no partir un carácter
            clean = clean.substring(0, end).strip();
        }
        return clean.isEmpty() ? "—" : clean;
    }

    private static void requireDates(Instant dueAt, Instant closeAt) {
        if (dueAt != null && closeAt != null && closeAt.isBefore(dueAt)) throw new DomainException(ErrorCode.VALIDATION);
    }

    private static DomainException notFound() { return new DomainException(ErrorCode.NOT_FOUND); }
}
