package cloud.aulasvirtuales.lms.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.NewUserWithoutPassword;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Cuentas sin contraseña (carga masiva): alta, primer acceso en la lista y sin bloqueo por intentos de entrar sin contraseña. */
class PasswordlessAccountTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired UserAccounts accounts;
    @Autowired AppUserRepository users;
    @Autowired RecordingEmailSender mails;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void seed() {
        t = fixtures.provision("sinclave");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
        mails.clear();
    }

    private UserAccount createWithoutPassword(String username, String email) {
        return TenantContext.runAs(t.tenantId(), () ->
                accounts.createWithoutPassword(new NewUserWithoutPassword(username, email, "Persona " + username, "es")));
    }

    private int login(String login, String password) {
        return mvc.post().uri("/api/auth/login").header("Host", t.host()).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange().getResponse().getStatus();
    }

    private int failedCount(UUID id) {
        return TenantContext.runAs(t.tenantId(), () -> users.findById(id).orElseThrow().getFailedLoginCount());
    }

    private DomainException failure(Runnable action) {
        return (DomainException) org.junit.jupiter.api.Assertions.assertThrows(DomainException.class, action::run);
    }

    @Test
    void anAccountIsCreatedActiveWithoutPasswordAndWithoutWelcome() {
        UserAccount u = createWithoutPassword("sin.clave", "sin.clave@" + t.slug() + ".test");
        assertThat(u.status()).isEqualTo(UserAccount.UserStatusView.ACTIVE);
        assertThat(u.hasPassword()).isFalse();
        assertThat(u.lastLoginAt()).isNull();
        boolean stored = TenantContext.runAs(t.tenantId(), () -> accounts.findById(u.id()).orElseThrow().hasPassword());
        assertThat(stored).isFalse();
        // la carga manda su bienvenida por la cola masiva: el alta no dispara la del carril transaccional
        assertThat(mails.sent()).isEmpty();
    }

    @Test
    void theUsernameFormatTheEmailUniquenessAndTheLocaleAreChecked() {
        createWithoutPassword("existente", "existente@" + t.slug() + ".test");

        for (String bad : new String[] {"ab", "Mayus", "con espacio", "x".repeat(65), "ñandú"}) {
            DomainException e = failure(() -> createWithoutPassword(bad, "otro@" + t.slug() + ".test"));
            assertThat(e.code()).as(bad).isEqualTo(ErrorCode.VALIDATION);
            assertThat(e.properties().get("errors").toString()).contains("username");
        }
        DomainException badEmail = failure(() -> createWithoutPassword("correo.malo", "no-es-correo"));
        assertThat(badEmail.code()).isEqualTo(ErrorCode.VALIDATION);
        assertThat(badEmail.properties().get("errors").toString()).contains("email");
        // más de 254 caracteres no es una dirección (y no se llega a evaluar la expresión, que retrocede con cadenas hostiles)
        DomainException tooLong = failure(() -> createWithoutPassword("correo.largo", "c".repeat(249) + "@x.org"));
        assertThat(tooLong.code()).isEqualTo(ErrorCode.VALIDATION);
        assertThat(tooLong.properties().get("errors").toString()).contains("email");
        DomainException hostile = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),
                () -> failure(() -> createWithoutPassword("correo.hostil", "x@" + ".a".repeat(100_000) + "@")));
        assertThat(hostile.properties().get("errors").toString()).contains("email");

        assertThat(failure(() -> createWithoutPassword("existente", "nuevo@" + t.slug() + ".test")).code()).isEqualTo(ErrorCode.CONFLICT);
        assertThat(failure(() -> createWithoutPassword("nuevo.usuario", "EXISTENTE@" + t.slug() + ".test")).code()).isEqualTo(ErrorCode.CONFLICT);

        DomainException locale = failure(() -> TenantContext.runAs(t.tenantId(), () ->
                accounts.createWithoutPassword(new NewUserWithoutPassword("idioma.malo", "idioma@" + t.slug() + ".test", "I", "fr"))));
        assertThat(locale.code()).isEqualTo(ErrorCode.VALIDATION);
        assertThat(locale.properties().get("errors").toString()).contains("locale");
    }

    @Test
    void loginToAnAccountWithoutPasswordFailsWithoutCountingForLockout() {
        UserAccount u = createWithoutPassword("sin.clave", "sin.clave@" + t.slug() + ".test");
        for (int i = 0; i < 10; i++) assertThat(login("sin.clave", "CualquierClave123")).isEqualTo(401);
        assertThat(failedCount(u.id())).isZero();
        assertThat(TenantContext.runAs(t.tenantId(), () -> accounts.findById(u.id()).orElseThrow().locked())).isFalse();
        // y al elegir su contraseña (restablecimiento) entra: nunca quedó bloqueada
        TenantContext.runAs(t.tenantId(), () -> accounts.changePassword(u.id(), accounts.preparePassword("ClaveNueva12345")));
        assertThat(login("sin.clave", "ClaveNueva12345")).isEqualTo(200);
    }

    @Test
    void loginWithAWrongPasswordStillCountsForLockout() {
        String id = api.createUser(admin, "con.clave");
        for (int i = 0; i < 5; i++) assertThat(login("con.clave", "incorrecta")).isEqualTo(401);
        assertThat(failedCount(UUID.fromString(id))).isEqualTo(5);
        assertThat(login("con.clave", "ClaveUser123")).isEqualTo(423);
    }

    @Test
    void theUsersListFiltersThoseWhoNeverLoggedIn() {
        createWithoutPassword("nunca.uno", "nunca.uno@" + t.slug() + ".test");
        createWithoutPassword("nunca.dos", "nunca.dos@" + t.slug() + ".test");
        UserAccount suspendida = createWithoutPassword("nunca.baja", "nunca.baja@" + t.slug() + ".test");
        api.patch(admin, "/api/tenant/users/" + suspendida.id(), "{\"status\":\"SUSPENDED\"}");
        api.createUser(admin, "ya.entro");
        assertThat(login("ya.entro", "ClaveUser123")).isEqualTo(200);

        MvcTestResult all = api.get(admin, "/api/tenant/users?size=50");
        assertThat(all.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(all)).contains("\"lastLoginAt\"").contains("\"hasPassword\"");

        MvcTestResult never = api.get(admin, "/api/tenant/users?neverLoggedIn=true&size=50");
        assertThat(never.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.<java.util.List<String>>json(never, "$.content[*].username")).containsExactlyInAnyOrder("nunca.uno", "nunca.dos");
        assertThat(TenantApi.<Integer>json(never, "$.totalElements")).isEqualTo(2);

        // se combina con la búsqueda y con el paginado
        MvcTestResult query = api.get(admin, "/api/tenant/users?neverLoggedIn=true&query=DOS");
        assertThat(TenantApi.<java.util.List<String>>json(query, "$.content[*].username")).containsExactly("nunca.dos");
        MvcTestResult paged = api.get(admin, "/api/tenant/users?neverLoggedIn=true&size=1&page=1");
        assertThat(TenantApi.<Integer>json(paged, "$.totalElements")).isEqualTo(2);
        assertThat(TenantApi.<java.util.List<String>>json(paged, "$.content[*].username")).hasSize(1);
        // false o ausente: la lista de siempre
        assertThat(TenantApi.<Integer>json(api.get(admin, "/api/tenant/users?neverLoggedIn=false"), "$.totalElements")).isEqualTo(5);
    }

    @Test
    void creatingAUserByHandIsUnchanged() {
        MvcTestResult r = api.post(admin, "/api/tenant/users",
                "{\"username\":\"a.mano\",\"email\":\"a.mano@%s.test\",\"displayName\":\"A mano\",\"password\":\"ClaveUser123\"}".formatted(t.slug()));
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        assertThat(TenantApi.<Boolean>json(r, "$.user.hasPassword")).isTrue();
        assertThat(mails.sent()).hasSize(1);
        assertThat(mails.sent().get(0).to()).isEqualTo("a.mano@" + t.slug() + ".test");
        assertThat(login("a.mano", "ClaveUser123")).isEqualTo(200);
    }
}
