package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Marca «obligatorio para el certificado» de un ítem: la cambia quien edita el curso; una página nunca cuenta. */
@Import(MaterialFlowSupport.MemoryStorage.class)
class RequiredForCertificateFlowTest extends MaterialFlowSupport {

    private MvcTestResult toggle(String token, String itemId, boolean required) {
        return api.put(token, "/api/tenant/items/" + itemId + "/required-for-certificate", "{\"required\":%s}".formatted(required));
    }

    @Test
    void editorTogglesTheFlag() {
        String s = section("Unidad 1");
        String item = link(s, "Guía", "https://example.org/guia");
        assertThat(getMaterial(teacher, false)).hasStatusOk().bodyJson().extractingPath("$.sections[0].items[0].requiredForCertificate").isEqualTo(true);

        assertThat(toggle(teacher, item, false)).hasStatusOk().bodyJson().extractingPath("$.requiredForCertificate").isEqualTo(false);
        assertThat(getMaterial(teacher, false)).hasStatusOk().bodyJson().extractingPath("$.sections[0].items[0].requiredForCertificate").isEqualTo(false);

        assertThat(toggle(teacher, item, true)).hasStatusOk().bodyJson().extractingPath("$.requiredForCertificate").isEqualTo(true);
    }

    @Test
    void studentCannotToggle() {
        String item = link(section("Unidad 1"), "Guía", "https://example.org/guia");
        assertThat(toggle(student, item, false)).hasStatus(403);
        assertThat(toggle(outsider, item, false)).hasStatus(403);
    }

    @Test
    void closedPeriodBlocksTheToggle() {
        String item = link(section("Unidad 1"), "Guía", "https://example.org/guia");
        closeCourse();
        readOnly(toggle(teacher, item, false));
    }

    @Test
    void pageItemsAreRejected() {
        String s = section("Unidad 1");
        String page = UUID.randomUUID().toString();
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, status, publish_at, page_html, page_doc)
                VALUES (?::uuid, ?, ?::uuid, ?::uuid, 'PAGE', 'Página', 50, 'PUBLISHED', now() - interval '1 minute', '<p>x</p>', '{}'::jsonb)""",
                page, t.tenantId(), courseId, s));
        assertThat(toggle(teacher, page, false)).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
    }
}
