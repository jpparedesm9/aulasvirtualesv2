package cloud.aulasvirtuales.lms.billing.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Perfiles de facturación guardados (spec docs/superpowers/specs/2026-11-21-checkout-unico-y-perfiles-de-facturacion-diseno.md §5.3):
 * cifrados, hasta 5 por ámbito con uno predeterminado, los de la institución con {@code billing:manage} y los personales solo para su
 * dueño. Uno de otra institución o personal de otro usuario responde 404 como uno inexistente. Los perfiles caen con las instituciones
 * de la prueba ({@code ON DELETE CASCADE}).
 */
class BillingProfileApiTest extends BillingTestSupport {

    private static final String URI = "/api/tenant/billing-profiles";
    private static final String COMPANY_RUC = "1791234561001";

    private static String body(String scope, String idType, String identification, String email, Boolean isDefault, Boolean consent) {
        return """
                {"scope":%s,"label":"Institución","idType":"%s","identification":"%s","name":"Maria Zambrano","address":"Av. Siempre Viva 742",
                 "phone":"0991234567","email":"%s","isDefault":%s,"consent":%s}"""
                .formatted(scope == null ? "null" : "\"" + scope + "\"", idType, identification, email, isDefault, consent);
    }

    private static String create(String scope) { return body(scope, "CEDULA", "1710034065", "maria@pagador.test", null, true); }

    private static int status(MvcTestResult r) { return r.getResponse().getStatus(); }

    private String loginUser(String username) {
        api.createUser(admin, username);
        return api.login(username, "ClaveUser123");
    }

    private String createdId(String token, String scope) {
        MvcTestResult r = api.post(token, URI, create(scope));
        assertThat(status(r)).as(TenantApi.body(r)).isEqualTo(200);
        return TenantApi.json(r, "$.id");
    }

    private long rows() { return superuserCount("SELECT count(*) FROM billing_profile WHERE tenant_id = '" + t.tenantId() + "'"); }

    @Test
    void listIsEmptyAndCanSave() {
        MvcTestResult r = api.get(admin, URI + "?scope=INSTITUTION");

        assertThat(status(r)).isEqualTo(200);
        assertThat((List<?>) TenantApi.json(r, "$.profiles")).isEmpty();
        assertThat((Boolean) TenantApi.json(r, "$.canSave")).isTrue();
        assertThat((Integer) TenantApi.json(r, "$.max")).isEqualTo(5);
    }

    @Test
    void createWithoutConsentIs422() {
        MvcTestResult r = api.post(admin, URI, body("INSTITUTION", "CEDULA", "1710034065", "maria@pagador.test", null, false));

        assertThat(status(r)).isEqualTo(422);
        assertThat((String) TenantApi.json(r, "$.field")).isEqualTo("consent");
        assertThat(rows()).isZero();
        MvcTestResult missing = api.post(admin, URI, body("INSTITUTION", "CEDULA", "1710034065", "maria@pagador.test", null, null));
        assertThat((String) TenantApi.json(missing, "$.field")).isEqualTo("consent");
        assertThat(rows()).isZero();
    }

    @Test
    void createStoresEncryptedAndReturnsData() {
        MvcTestResult r = api.post(admin, URI, body("INSTITUTION", "CEDULA", "171003406-5", "maria@pagador.test", null, true));

        assertThat(status(r)).isEqualTo(200);
        assertThat((String) TenantApi.json(r, "$.label")).isEqualTo("Institución");
        assertThat((Boolean) TenantApi.json(r, "$.isDefault")).isTrue();
        assertThat((String) TenantApi.json(r, "$.data.identification")).isEqualTo("1710034065");   // normalizada
        assertThat((String) TenantApi.json(r, "$.updatedAt")).isNotBlank();
        assertThat((Boolean) TenantApi.json(r, "$.readable")).isTrue();
        MvcTestResult list = api.get(admin, URI + "?scope=INSTITUTION");
        assertThat((Boolean) TenantApi.json(list, "$.profiles[0].readable")).isTrue();
        Map<String, Object> data = TenantApi.json(list, "$.profiles[0].data");
        assertThat(data).containsExactlyInAnyOrderEntriesOf(Map.of("idType", "CEDULA", "identification", "1710034065", "name", "Maria Zambrano",
                "address", "Av. Siempre Viva 742", "phone", "0991234567", "email", "maria@pagador.test"));
        String stored = superuserString("SELECT encode(data_enc, 'escape') FROM billing_profile WHERE tenant_id = '" + t.tenantId() + "'");
        assertThat(stored).doesNotContain("1710034065").doesNotContain("maria@pagador.test");
        assertThat(superuserString("SELECT consent_by::text FROM billing_profile WHERE tenant_id = '" + t.tenantId() + "' AND owner_user_id IS NULL"))
                .isEqualTo(t.adminUserId().toString());
    }

    @Test
    void firstProfileIsDefaultAndSecondDefaultMovesIt() {
        String first = createdId(admin, "INSTITUTION");
        MvcTestResult second = api.post(admin, URI, body("INSTITUTION", "CEDULA", "1710034065", "otra@pagador.test", false, true));
        assertThat((Boolean) TenantApi.json(second, "$.isDefault")).isFalse();
        MvcTestResult third = api.post(admin, URI, body("INSTITUTION", "CEDULA", "1710034065", "tercera@pagador.test", true, true));
        assertThat((Boolean) TenantApi.json(third, "$.isDefault")).isTrue();

        MvcTestResult list = api.get(admin, URI + "?scope=INSTITUTION");
        List<String> defaults = TenantApi.json(list, "$.profiles[?(@.isDefault == true)].id");
        assertThat(defaults).containsExactly((String) TenantApi.json(third, "$.id"));
        assertThat((List<?>) TenantApi.json(list, "$.profiles")).hasSize(3);
        // marcar con PUT también lo mueve
        MvcTestResult put = api.put(admin, URI + "/" + first, body(null, "CEDULA", "1710034065", "maria@pagador.test", true, null));
        assertThat(status(put)).isEqualTo(200);
        List<String> after = TenantApi.json(api.get(admin, URI + "?scope=INSTITUTION"), "$.profiles[?(@.isDefault == true)].id");
        assertThat(after).containsExactly(first);
    }

    @Test
    void sixthProfileIs409() {
        for (int i = 0; i < 5; i++) createdId(admin, "INSTITUTION");

        MvcTestResult r = api.post(admin, URI, create("INSTITUTION"));

        assertThat(status(r)).isEqualTo(409);
        assertThat((String) TenantApi.json(r, "$.code")).isEqualTo("BILLING_PROFILE_LIMIT");
        assertThat(rows()).isEqualTo(5);
        // el tope es por ámbito: el personal del mismo administrador sigue libre
        assertThat(status(api.post(admin, URI, create("PERSONAL")))).isEqualTo(200);
    }

    @Test
    void companyRucIsAcceptedAndTypeMustMatch() {
        MvcTestResult ruc = api.post(admin, URI, body("INSTITUTION", "RUC", COMPANY_RUC, "maria@pagador.test", null, true));
        assertThat(status(ruc)).isEqualTo(200);
        assertThat((String) TenantApi.json(ruc, "$.data.idType")).isEqualTo("RUC");

        MvcTestResult mismatch = api.post(admin, URI, body("INSTITUTION", "CEDULA", COMPANY_RUC, "maria@pagador.test", null, true));
        assertThat(status(mismatch)).isEqualTo(422);
        assertThat((String) TenantApi.json(mismatch, "$.field")).isEqualTo("payer.identification");
        assertThat(TenantApi.body(mismatch)).doesNotContain(COMPANY_RUC);

        MvcTestResult badType = api.post(admin, URI, body("INSTITUTION", "PASAPORTE", "1710034065", "maria@pagador.test", null, true));
        assertThat(status(badType)).isEqualTo(422);
        assertThat((String) TenantApi.json(badType, "$.field")).isEqualTo("payer.idType");
        MvcTestResult badScope = api.post(admin, URI, create("OTRO"));
        assertThat(status(badScope)).isEqualTo(422);
        assertThat((String) TenantApi.json(badScope, "$.field")).isEqualTo("scope");
        assertThat(status(api.get(admin, URI + "?scope=OTRO"))).isEqualTo(422);
        MvcTestResult emptyName = api.post(admin, URI, create("INSTITUTION").replace("Maria Zambrano", "&="));
        assertThat((String) TenantApi.json(emptyName, "$.field")).isEqualTo("payer.name");
        assertThat(rows()).isEqualTo(1);
    }

    @Test
    void emailFollowsTheSameRuleAsThePayment() {
        // el saneado lo deja pasar, pero @Email del cuerpo del pago lo rechaza: el perfil no puede aceptarlo y fallar luego al pagar
        MvcTestResult badEmail = api.post(admin, URI, body("INSTITUTION", "CEDULA", "1710034065", "juan..perez@empresa.com", null, true));
        assertThat(status(badEmail)).isEqualTo(422);
        assertThat((String) TenantApi.json(badEmail, "$.field")).isEqualTo("payer.email");
        assertThat(TenantApi.body(badEmail)).doesNotContain("juan..perez");
        // los topes del cuerpo del pago, con el mismo campo
        MvcTestResult longName = api.post(admin, URI, create("INSTITUTION").replace("Maria Zambrano", "x".repeat(101)));
        assertThat(status(longName)).isEqualTo(422);
        assertThat((String) TenantApi.json(longName, "$.field")).isEqualTo("payer.name");
        MvcTestResult noPhone = api.post(admin, URI, create("INSTITUTION").replace("\"0991234567\"", "null"));
        assertThat(status(noPhone)).isEqualTo(422);
        assertThat((String) TenantApi.json(noPhone, "$.field")).isEqualTo("payer.phone");
        // y también al editar
        String id = createdId(admin, "INSTITUTION");
        MvcTestResult put = api.put(admin, URI + "/" + id, body(null, "CEDULA", "1710034065", "juan..perez@empresa.com", null, null));
        assertThat(status(put)).isEqualTo(422);
        assertThat((String) TenantApi.json(put, "$.field")).isEqualTo("payer.email");
        assertThat(rows()).isEqualTo(1);
    }

    @Test
    void institutionScopeNeedsBillingManage() {
        String id = createdId(admin, "INSTITUTION");
        String plain = loginUser("plain");

        assertThat(status(api.get(plain, URI + "?scope=INSTITUTION"))).isEqualTo(403);
        assertThat(status(api.post(plain, URI, create("INSTITUTION")))).isEqualTo(403);
        assertThat(status(api.put(plain, URI + "/" + id, create(null)))).isEqualTo(403);
        assertThat(status(api.delete(plain, URI + "/" + id))).isEqualTo(403);
        assertThat(rows()).isEqualTo(1);
        // el ámbito personal no pide permisos
        assertThat(status(api.post(plain, URI, create("PERSONAL")))).isEqualTo(200);
        assertThat((List<?>) TenantApi.json(api.get(plain, URI + "?scope=PERSONAL"), "$.profiles")).hasSize(1);
    }

    @Test
    void personalProfilesAreInvisibleToOtherUsers() {
        String mine = createdId(admin, "PERSONAL");
        String other = loginUser("otro");

        assertThat((List<?>) TenantApi.json(api.get(other, URI + "?scope=PERSONAL"), "$.profiles")).isEmpty();
        assertThat(status(api.put(other, URI + "/" + mine, create(null)))).isEqualTo(404);
        assertThat(status(api.delete(other, URI + "/" + mine))).isEqualTo(404);
        assertThat(status(api.put(admin, URI + "/" + UUID.randomUUID(), create(null)))).isEqualTo(404);
        // el personal del administrador tampoco aparece en la lista de la institución
        assertThat((List<?>) TenantApi.json(api.get(admin, URI + "?scope=INSTITUTION"), "$.profiles")).isEmpty();
        assertThat((List<?>) TenantApi.json(api.get(admin, URI + "?scope=PERSONAL"), "$.profiles")).hasSize(1);
    }

    @Test
    void otherTenantSeesNothing() {
        String institution = createdId(admin, "INSTITUTION");
        String personal = createdId(admin, "PERSONAL");
        var other = provision("otra");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());

        assertThat((List<?>) TenantApi.json(otherApi.get(otherAdmin, URI + "?scope=INSTITUTION"), "$.profiles")).isEmpty();
        assertThat((List<?>) TenantApi.json(otherApi.get(otherAdmin, URI + "?scope=PERSONAL"), "$.profiles")).isEmpty();
        for (String id : List.of(institution, personal)) {
            assertThat(status(otherApi.put(otherAdmin, URI + "/" + id, create(null)))).isEqualTo(404);
            assertThat(status(otherApi.delete(otherAdmin, URI + "/" + id))).isEqualTo(404);
        }
        // la sesión de esta institución tampoco vale en el host de la otra
        assertThat(status(otherApi.get(admin, URI + "?scope=INSTITUTION"))).isIn(401, 403);
        assertThat(rows()).isEqualTo(2);
        assertThat(rlsCount(other.tenantId())).isZero();
        assertThat(rlsCount(t.tenantId())).isEqualTo(2);
    }

    @Test
    void deleteDefaultPromotesNewest() {
        String first = createdId(admin, "INSTITUTION");
        String second = createdId(admin, "INSTITUTION");
        String third = createdId(admin, "INSTITUTION");
        superuser("UPDATE billing_profile SET updated_at = now() - interval '1 hour' WHERE id = '" + third + "'");

        MvcTestResult r = api.delete(admin, URI + "/" + first);

        assertThat(status(r)).isEqualTo(204);
        MvcTestResult list = api.get(admin, URI + "?scope=INSTITUTION");
        assertThat((List<String>) TenantApi.json(list, "$.profiles[*].id")).containsExactlyInAnyOrder(second, third);
        assertThat((List<String>) TenantApi.json(list, "$.profiles[?(@.isDefault == true)].id")).containsExactly(second);
        // borrar uno que no es el predeterminado no lo mueve
        assertThat(status(api.delete(admin, URI + "/" + third))).isEqualTo(204);
        assertThat((List<String>) TenantApi.json(api.get(admin, URI + "?scope=INSTITUTION"), "$.profiles[?(@.isDefault == true)].id")).containsExactly(second);
        assertThat(status(api.delete(admin, URI + "/" + third))).isEqualTo(404);
    }

    @Test
    void updateChangesDataAndKeepsConsent() {
        String id = createdId(admin, "INSTITUTION");
        String consentBefore = superuserString("SELECT consent_at::text || consent_by::text FROM billing_profile WHERE id = '" + id + "'");

        String json = body(null, "RUC", COMPANY_RUC, "facturas@empresa.test", null, null).replace("\"Institución\"", "\"Empresa\"");
        MvcTestResult r = api.put(admin, URI + "/" + id, json);

        assertThat(status(r)).isEqualTo(200);
        assertThat((String) TenantApi.json(r, "$.label")).isEqualTo("Empresa");
        assertThat((String) TenantApi.json(r, "$.data.identification")).isEqualTo(COMPANY_RUC);
        assertThat((String) TenantApi.json(r, "$.data.email")).isEqualTo("facturas@empresa.test");
        assertThat((Boolean) TenantApi.json(r, "$.isDefault")).isTrue();   // sin isDefault no se desmarca
        assertThat(superuserString("SELECT consent_at::text || consent_by::text FROM billing_profile WHERE id = '" + id + "'")).isEqualTo(consentBefore);
        assertThat(superuserString("SELECT updated_by::text FROM billing_profile WHERE id = '" + id + "'")).isEqualTo(t.adminUserId().toString());
        // una etiqueta en blanco se guarda como sin etiqueta; una de más de 40 caracteres es 422
        MvcTestResult blank = api.put(admin, URI + "/" + id, json.replace("\"Empresa\"", "\"  \""));
        assertThat((Object) TenantApi.json(blank, "$.label")).isNull();
        MvcTestResult tooLong = api.put(admin, URI + "/" + id, json.replace("\"Empresa\"", "\"" + "x".repeat(41) + "\""));
        assertThat(status(tooLong)).isEqualTo(422);
        assertThat((String) TenantApi.json(tooLong, "$.field")).isEqualTo("label");
    }

    private String superuserString(String sql) {
        try (var c = java.sql.DriverManager.getConnection(env.getRequiredProperty("spring.flyway.url"), env.getRequiredProperty("spring.flyway.user"),
                env.getRequiredProperty("spring.flyway.password")); var st = c.createStatement(); var rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Filas visibles con el rol de la aplicación (sujeto a la RLS) y el contexto de la institución indicada. */
    private long rlsCount(UUID tenantId) {
        JdbcTemplate raw = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            raw.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, tenantId.toString());
            return raw.queryForObject("SELECT count(*) FROM billing_profile", Long.class);
        });
    }
}
