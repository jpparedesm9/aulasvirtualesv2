package cloud.aulasvirtuales.lms;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.core.env.Environment;

/**
 * Schema invariant: every table of the public schema with a {@code tenant_id} column (except {@code tenant_domain}, which
 * is queried before knowing the tenant) has RLS enabled and forced and the {@code tenant_isolation} policy with
 * USING and WITH CHECK. A new table with tenant_id forces updating {@link #EXPECTED}, and therefore reviewing its RLS.
 */
class RlsInvariantTest extends AbstractIntegrationTest {

    static final Set<String> EXPECTED = new TreeSet<>(Set.of("app_user", "refresh_token", "password_reset_token",
            "tenant_auth_method", "scope_node", "role", "role_capability", "role_assignment", "asset", "tenant_theme",
            "course_category", "course", "cohort", "cohort_member", "enrol_method", "enrollment", "backup_job", "backup_policy",
            "media_video", "course_section", "course_item", "tenant_quota",
            "site_home", "site_home_revision", "site_maintenance", "ai_chat_cache",
            "notification", "notification_preference",
            "forum_space", "forum_topic", "forum_post", "forum_reaction", "forum_read", "forum_report", "forum_attachment", "forum_activity", "forum_video", "forum_post_embedding",
            "media_video_knowledge", "media_video_chunk", "media_video_chunk_embedding",
            "badge_award", "activity_mark", "item_progress",
            "assignment_activity", "assignment_submission", "assignment_submission_file",
            "event", "event_series", "event_attendance", "calendar_feed", "event_recording", "event_meeting_join", "event_meeting_session", "course_group", "course_group_member", "academic_period",
            "course_certificate", "certificate_endorsement",
            "certificate_template", "certificate", "certificate_check", "certificate_order", "certificate_sweep",
            "gradebook_category", "gradebook_item", "gradebook_cell", "gradebook_cell_history", "gradebook_snapshot", "gradebook_template",
            "quiz_question_category", "quiz_question", "quiz_import", "quiz_activity", "quiz_slot", "quiz_override", "quiz_attempt", "quiz_attempt_question", "quiz_grade_history",
            "scorm_activity", "scorm_package", "scorm_sco", "scorm_attempt", "scorm_track",
            "user_import_job", "user_import_row", "welcome_queue",
            "user_external_identity", "billing_profile",
            "unit_design", "unit_design_source", "designer_access"));

    @Autowired Environment env;

    private JdbcTemplate ownerJdbc() {
        // schema owner credentials (Flyway): tables and policies are catalogs readable by any role
        return new JdbcTemplate(new DriverManagerDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password")));
    }

    private List<String> tenantTables(JdbcTemplate jdbc) {
        return jdbc.queryForList("""
                SELECT DISTINCT c.table_name FROM information_schema.columns c
                JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
                WHERE c.table_schema = 'public' AND c.column_name = 'tenant_id' AND t.table_type = 'BASE TABLE'
                  AND c.table_name NOT IN ('tenant_domain', 'ai_call', 'tenant_subscription', 'billing_payment', 'billing_coupon_redemption', 'membership_offer', 'member_subscription', 'ledger_entry', 'withdrawal', 'withdrawal_event',
                                           'billing_exemption', 'tenant_usage_month', 'tenant_credit', 'tenant_pack_order', 'payment_intent',
                                           'sso_flow', 'sso_pass',
                                           -- media_document_job: global (tenant_id is null for platform tests), isolated by the media module, not backed up (V65)
                                           'media_document_job')  -- sso_flow y sso_pass: globales y temporales, el regreso central las lee sin institución (V54); ai_call y cobros (también V42): tablas globales que lista el portal
                ORDER BY c.table_name""", String.class);
    }

    @Test
    void everyTenantScopedTableIsExpectedAndProtectedByForcedRls() {
        JdbcTemplate jdbc = ownerJdbc();
        List<String> tables = tenantTables(jdbc);

        assertThat(tables).containsExactlyInAnyOrderElementsOf(EXPECTED);

        for (String table : tables) {
            Map<String, Object> rel = jdbc.queryForMap(
                    "SELECT relrowsecurity, relforcerowsecurity FROM pg_class WHERE oid = ('public.' || quote_ident(?))::regclass", table);
            assertThat(rel.get("relrowsecurity")).as("RLS activada en %s", table).isEqualTo(true);
            assertThat(rel.get("relforcerowsecurity")).as("RLS forzada en %s", table).isEqualTo(true);

            List<Map<String, Object>> policies = jdbc.queryForList(
                    "SELECT qual, with_check FROM pg_policies WHERE schemaname = 'public' AND tablename = ? AND policyname = 'tenant_isolation'",
                    table);
            assertThat(policies).as("política tenant_isolation en %s", table).hasSize(1);
            assertThat(policies.get(0).get("qual")).as("USING en %s", table).isNotNull();
            assertThat(policies.get(0).get("with_check")).as("WITH CHECK en %s", table).isNotNull();
        }
    }

    @Test
    void onlyTheWebhookLookupTablesHaveAPolicyBesidesTenantIsolation() {
        // webhooks without a tenant in the session (video service: media_video; RealtimeKit: event and event_recording, V39) need definer_lookup;
        // any other extra policy must be reviewed by hand
        List<Map<String, Object>> others = ownerJdbc().queryForList(
                "SELECT tablename, policyname FROM pg_policies WHERE schemaname = 'public' AND policyname <> 'tenant_isolation'");
        assertThat(others).containsExactlyInAnyOrder(
                Map.of("tablename", "media_video", "policyname", "definer_lookup"),
                Map.of("tablename", "event", "policyname", "definer_lookup"),
                Map.of("tablename", "event_recording", "policyname", "definer_lookup"));
    }
}
