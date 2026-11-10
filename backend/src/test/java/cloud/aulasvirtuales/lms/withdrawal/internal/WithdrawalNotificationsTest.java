package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WithdrawalNotificationsTest extends WithdrawalTestSupport {

    @Autowired WithdrawalService service;
    @Autowired RecordingEmailSender mails;
    @Autowired Messages messages;
    @Autowired UserAccounts accounts;
    @Autowired Permissions permissions;

    @BeforeEach
    void clearMails() { mails.clear(); }

    @AfterEach
    void restoreMails() { mails.clear(); }

    private long notices(String type, String extraWhere) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND type = '" + type + "'" + extraWhere);
    }

    private long noticesOf(UUID userId, String type) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND user_id = '" + userId + "' AND type = '" + type + "'");
    }

    private UUID secondAdmin() {
        return TenantContext.runAs(t.tenantId(), () -> {
            UUID id = accounts.create(new NewUser("admin2", "admin2@" + t.slug() + ".test", "Admin Dos", "ClaveLarga123", "es")).id();
            permissions.assignRoles(id, List.of("admin"));
            return id;
        });
    }

    private Withdrawal requestPaypal(long cents) {
        return service.request(t.tenantId(), t.adminUserId(), cents, currentPct(), WithdrawalMethod.PAYPAL, DestinationsTest.paypal("pagos@instituto.test"));
    }

    @Test
    void eachStepNotifiesTheInstitutionOnceAndRepeatsDoNot() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = requestPaypal(10_000);
        assertThat(notices("withdrawal.requested", " AND params->>0 = 'USD 100.00' AND params->>1 = 'USD 100.00' AND params->>4 = '24'")).isEqualTo(1);
        service.approve(w.id(), rootId);
        service.approve(w.id(), rootId);
        assertThat(notices("withdrawal.approved", "")).isEqualTo(1);
        service.markPaid(w.id(), rootId, "PP-123");
        service.markPaid(w.id(), rootId, "PP-123");
        assertThat(notices("withdrawal.paid", " AND params->>3 = 'PP-123' AND link = '/admin/withdrawals'")).isEqualTo(1);
    }

    @Test
    void everyAdminOfTheInstitutionReceivesTheNoticesAndNobodyElse() {
        UUID second = secondAdmin();
        credit(t.tenantId(), 10_000);
        Withdrawal w = requestPaypal(10_000);
        service.approve(w.id(), rootId);
        for (String type : List.of("withdrawal.requested", "withdrawal.approved")) {
            assertThat(noticesOf(t.adminUserId(), type)).as(type + " first admin").isEqualTo(1);
            assertThat(noticesOf(second, type)).as(type + " second admin").isEqualTo(1);
            assertThat(notices(type, "")).as(type + " total").isEqualTo(2);
        }
    }

    @Test
    void rejectionCarriesTheReasonAndCancellationDoesNotNotify() {
        credit(t.tenantId(), 10_000);
        Withdrawal a = requestPaypal(4_000);
        service.reject(a.id(), rootId, "Correo de PayPal incorrecto");
        assertThat(notices("withdrawal.rejected", " AND params->>3 = 'Correo de PayPal incorrecto'")).isEqualTo(1);
        Withdrawal b = requestPaypal(4_000);
        service.cancel(t.tenantId(), t.adminUserId(), b.id());
        assertThat(notices("withdrawal.rejected", "")).isEqualTo(1);
        assertThat(notices("withdrawal.approved", "")).isZero();
    }

    @Test
    void newRequestEmailsThePlatformContactWithoutTheDestination() {
        settings.update(rootId, Map.of(SettingKeys.BILLING_CONTACT_EMAIL, "cobros@plataforma.test"));
        credit(t.tenantId(), 10_000);
        service.request(t.tenantId(), t.adminUserId(), 10_000, currentPct(), WithdrawalMethod.BANK, DestinationsTest.bank("2201 3344 5566"));
        EmailMessage m = mails.sent().stream().filter(x -> x.to().equals("cobros@plataforma.test")).findFirst().orElseThrow();
        assertThat(m.subject()).contains(t.slug()).contains("USD 100.00");
        assertThat(m.body() + m.html()).doesNotContain(ACCOUNT).doesNotContain(DOCUMENT).doesNotContain("Instituto Andino");
        assertThat(m.body()).contains("Transferencia bancaria").doesNotContain("BANK");
    }

    @Test
    void aBlankOrMissingContactEmailSendsNoPlatformMail() {
        settings.update(rootId, Map.of(SettingKeys.BILLING_CONTACT_EMAIL, ""));
        credit(t.tenantId(), 10_000);
        Withdrawal w = requestPaypal(10_000);
        assertThat(mails.sent()).noneMatch(m -> m.subject().contains(t.slug()));
        assertThat(withdrawals.byId(w.id()).orElseThrow().status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(notices("withdrawal.requested", "")).isEqualTo(1);
    }

    @Test
    void noticesAndMailNeverCarryTheDestination() {
        settings.update(rootId, Map.of(SettingKeys.BILLING_CONTACT_EMAIL, "cobros@plataforma.test"));
        credit(t.tenantId(), 10_000);
        Withdrawal w = service.request(t.tenantId(), t.adminUserId(), 10_000, currentPct(), WithdrawalMethod.BANK, DestinationsTest.bank("2201 3344 5566"));
        service.approve(w.id(), rootId);
        service.markPaid(w.id(), rootId, "TRF-0001");
        assertThat(notices("withdrawal.requested", "") + notices("withdrawal.approved", "") + notices("withdrawal.paid", "")).isEqualTo(3);
        assertThat(superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND (params::text LIKE '%" + ACCOUNT
                + "%' OR params::text LIKE '%" + DOCUMENT + "%')")).isZero();
        assertThat(mails.sent()).isNotEmpty().allSatisfy(m -> assertThat(m.subject() + "\n" + m.body() + "\n" + m.html())
                .doesNotContain(ACCOUNT).doesNotContain(DOCUMENT).doesNotContain("2201").doesNotContain("Instituto Andino"));
    }

    @Test
    void aFailingMailNeverUndoesTheTransition() {
        settings.update(rootId, Map.of(SettingKeys.BILLING_CONTACT_EMAIL, "cobros@plataforma.test"));
        mails.failing(true);
        credit(t.tenantId(), 10_000);
        Withdrawal w = requestPaypal(10_000);
        assertThat(withdrawals.byId(w.id()).orElseThrow().status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(notices("withdrawal.requested", "")).isEqualTo(1);   // el aviso persistido sale aunque el correo falle
        assertThat(service.approve(w.id(), rootId).changed()).isTrue();
        assertThat(notices("withdrawal.approved", "")).isEqualTo(1);
    }

    @Test
    void everyTypeHasItsTextsInBothLanguages() {
        for (String type : List.of("requested", "approved", "paid", "rejected")) {
            for (Locale locale : List.of(Locale.forLanguageTag("es"), Locale.ENGLISH)) {
                for (String part : List.of("title", "body", "email.subject", "email.body", "pref.label", "pref.description")) {
                    String key = "notification.withdrawal." + type + "." + part;
                    assertThat(messages.get(locale, key, "USD 1.00", "USD 0.90", "2026-10-14", "X", "24")).as(key + " " + locale).isNotEqualTo(key);
                }
            }
        }
        for (Locale locale : List.of(Locale.forLanguageTag("es"), Locale.ENGLISH)) {
            for (String part : List.of("subject", "preheader", "heading", "body", "method", "method.paypal", "method.bank", "footer")) {
                String key = "mail.withdrawal-requested." + part;
                assertThat(messages.get(locale, key, "slug", "USD 1.00", "USD 0.90", 24)).as(key + " " + locale).isNotEqualTo(key);
            }
        }
    }
}
