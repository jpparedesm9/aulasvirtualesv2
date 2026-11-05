package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemBlock;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.SectionRef;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** Apartado ({@code block}) de los ítems: altas, actividades, movimientos, subida de vídeo, grabaciones y la SPI {@link Materials#section}. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialBlocksFlowTest extends MaterialFlowSupport {

    @Autowired Materials materials;

    @AfterEach
    void clearSecurity() { SecurityContextHolder.clearContext(); }

    private <T> T asTeacher(Supplier<T> action) {
        var principal = new AuthenticatedPrincipal(UUID.fromString(teacherId), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return TenantContext.runAs(t.tenantId(), action);
    }

    private UUID course() { return UUID.fromString(courseId); }

    private String items(String sectionId) { return "/api/tenant/sections/" + sectionId + "/items"; }

    /** Enlace con apartado explícito; devuelve su id. */
    private String linkIn(String sectionId, String title, String block) {
        var r = api.post(teacher, items(sectionId),
                "{\"kind\":\"LINK\",\"title\":\"%s\",\"url\":\"https://example.org/%s\",\"block\":\"%s\"}".formatted(title, title, block));
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.block").isEqualTo(block);
        return TenantApi.json(r, "$.id");
    }

    /** Un campo del ítem en el material de la docente. */
    private Object itemField(Object itemId, String field) {
        List<Object> v = TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')]." + field);
        assertThat(v).as("ítem %s en el material", itemId).hasSize(1);
        return v.get(0);
    }

    private String move(String itemId, String body) {
        var r = api.post(teacher, "/api/tenant/items/" + itemId + "/move", body);
        assertThat(r).hasStatusOk();
        return TenantApi.json(r, "$.block");
    }

    @Test
    void createLinkDefaultsToResourcesAndAcceptsBlock() {
        String s = section("Unidad 1");
        assertThat(api.post(teacher, items(s), "{\"kind\":\"LINK\",\"url\":\"https://example.org/a\"}"))
                .hasStatus(201).bodyJson().extractingPath("$.block").isEqualTo("RESOURCES");
        assertThat(api.post(teacher, items(s), "{\"kind\":\"LINK\",\"url\":\"https://example.org/b\",\"block\":\"PROJECT\"}"))
                .hasStatus(201).bodyJson().extractingPath("$.block").isEqualTo("PROJECT");
        assertThat(api.post(teacher, items(s), "{\"kind\":\"LINK\",\"url\":\"https://example.org/c\",\"block\":\"OTRO\"}")).hasStatus(400);
    }

    @Test
    void activityItemsDefaultToActivities() {
        UUID s = UUID.fromString(section("Unidad 1"));
        UUID forum = asTeacher(() -> materials.createActivityItem(course(), s, "Foro", ItemKind.FORUM));
        UUID exam = asTeacher(() -> materials.createActivityItem(course(), s, "Examen", ItemKind.ASSIGNMENT,
                ItemBlock.ASSESSMENT));
        assertThat(itemField(forum, "block")).isEqualTo("ACTIVITIES");
        assertThat(itemField(exam, "block")).isEqualTo("ASSESSMENT");
    }

    @Test
    void moveKeepsBlockWhenAbsentAndChangesItWhenGiven() {
        String a = section("A");
        String b = section("B");
        String item = linkIn(a, "uno", "PROJECT");
        assertThat(move(item, "{\"sectionId\":\"%s\",\"position\":0}".formatted(b))).isEqualTo("PROJECT");
        assertThat(move(item, "{\"sectionId\":\"%s\",\"position\":0,\"block\":\"LIVE\"}".formatted(b))).isEqualTo("LIVE");
        assertThat(itemField(item, "block")).isEqualTo("LIVE");
        assertThat(itemField(item, "sectionId")).isEqualTo(b);
    }

    @Test
    void moveDownInsideSameSectionLandsWhereDropped() {
        String s = section("Unidad 1");
        String a = linkIn(s, "a", "RESOURCES");
        linkIn(s, "x", "ACTIVITIES");
        linkIn(s, "b", "RESOURCES");
        linkIn(s, "c", "RESOURCES");
        move(a, "{\"sectionId\":\"%s\",\"position\":2}".formatted(s));
        assertThat(itemTitles(teacher, s)).containsExactly("x", "b", "a", "c");
        assertThat(TenantApi.<List<Object>>json(getMaterial(teacher, false), "$.sections[0].items[*].position")).containsExactly(0, 1, 2, 3);
    }

    @Test
    void videoUploadTicketHonoursBlock() {
        setVideoProvider(MediaProvider.S3);
        String s = section("Unidad 1");
        var r = api.post(teacher, "/api/tenant/courses/" + courseId + "/material/video-uploads",
                "{\"sectionId\":\"%s\",\"filename\":\"clase.mp4\",\"sizeBytes\":100,\"contentType\":\"video/mp4\",\"block\":\"LIVE\"}".formatted(s));
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.provider").isEqualTo("S3");
        assertThat(itemField(TenantApi.json(r, "$.itemId"), "block")).isEqualTo("LIVE");
    }

    @Test
    void publishedRecordingLandsInLive() {
        String s = section("Unidad 1");
        UUID asset = UUID.randomUUID();
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, purpose)
                VALUES (?, ?, ?, 'video/mp4', 5000, 'clase.mp4', 'PRIVATE', 'READY', 'COURSE_VIDEO')""",
                asset, t.tenantId(), "t/" + t.tenantId() + "/prv/2026/" + asset));
        UUID item = asTeacher(() -> materials.publishRecording(course(), UUID.fromString(s), asset, "Clase 1", 5000, 3600,
                UUID.fromString(teacherId)));
        assertThat(itemField(item, "block")).isEqualTo("LIVE");
    }

    @Test
    void sectionRefReportsLiveness() {
        String s = section("Unidad 1");
        UUID id = UUID.fromString(s);
        Optional<SectionRef> draft = asTeacher(() -> materials.section(id, Instant.now()));
        assertThat(draft).contains(new SectionRef(id, course(), "Unidad 1", 0, false));
        publishSection(s);
        assertThat(asTeacher(() -> materials.section(id, Instant.now()))).get().extracting(SectionRef::live).isEqualTo(true);
        assertThat(asTeacher(() -> materials.section(UUID.randomUUID(), Instant.now()))).isEmpty();
    }

    @Test
    void itemViewCarriesBlock() {
        String s = section("Unidad 1");
        linkIn(s, "uno", "RESOURCES");
        assertThat(getMaterial(teacher, false)).hasStatusOk().bodyJson().extractingPath("$.sections[0].items[0].block").isEqualTo("RESOURCES");
    }

    /** Programa la unidad para dentro de dos horas; devuelve la fecha enviada. */
    private String schedule(String sectionId) {
        String when = Instant.now().plus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString();
        assertThat(api.put(teacher, "/api/tenant/sections/" + sectionId + "/publication",
                "{\"status\":\"SCHEDULED\",\"publishAt\":\"%s\"}".formatted(when))).hasStatusOk();
        return when;
    }

    @Test
    void studentViewListsFutureScheduledSectionAsLockedPlaceholder() throws Exception {
        String open = section("Unidad abierta");
        publishSection(open);
        String locked = section("Unidad futura");
        linkIn(locked, "secreto", "RESOURCES");
        assertThat(api.patch(teacher, "/api/tenant/sections/" + locked, "{\"summary\":\"resumen-reservado\"}")).hasStatusOk();
        String when = schedule(locked);

        var view = getMaterial(student, false);
        assertThat(view).bodyJson().extractingPath("$.sections.length()").isEqualTo(2);
        assertThat(view).bodyJson().extractingPath("$.sections[1].id").isEqualTo(locked);
        assertThat(view).bodyJson().extractingPath("$.sections[1].title").isEqualTo("Unidad futura");
        assertThat(view).bodyJson().extractingPath("$.sections[1].status").isEqualTo("SCHEDULED");
        assertThat(view).bodyJson().extractingPath("$.sections[1].visibleToStudents").isEqualTo(false);
        assertThat(view).bodyJson().extractingPath("$.sections[1].items.length()").isEqualTo(0);
        assertThat(Instant.parse(TenantApi.json(view, "$.sections[1].publishAt"))).isEqualTo(Instant.parse(when));
        assertThat(view.getResponse().getContentAsString()).doesNotContain("secreto");
        // el marcador solo lleva título y fecha (spec §4.2): el resumen va vacío
        assertThat(view).bodyJson().extractingPath("$.sections[1].summary").isEqualTo("");
        assertThat(view.getResponse().getContentAsString()).doesNotContain("resumen-reservado");
        // la docente en vista de estudiante ve lo mismo
        assertThat(getMaterial(teacher, true)).bodyJson().extractingPath("$.sections[1].visibleToStudents").isEqualTo(false);
    }

    @Test
    void studentViewStillHidesDraftSections() {
        section("Borrador");
        String locked = section("Futura");
        schedule(locked);
        assertThat(getMaterial(student, false)).bodyJson().extractingPath("$.sections.length()").isEqualTo(1);
        assertThat(getMaterial(student, false)).bodyJson().extractingPath("$.sections[0].title").isEqualTo("Futura");
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections.length()").isEqualTo(2);
    }

    @Test
    void progressIgnoresLockedPlaceholders() throws Exception {
        String open = section("Unidad abierta");
        publishSection(open);
        publishItem(link(open, "Lectura", "https://example.org/l"));
        String locked = section("Unidad futura");
        publishItem(link(locked, "Oculta", "https://example.org/o"));
        schedule(locked);

        var mine = api.get(student, "/api/tenant/courses/" + courseId + "/progress");
        assertThat(mine).hasStatusOk();
        assertThat(TenantApi.<Integer>json(mine, "$.course.total")).isEqualTo(1);
        assertThat(mine.getResponse().getContentAsString()).doesNotContain(locked);
    }
}
