package cloud.aulasvirtuales.lms.withdrawal.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WithdrawalNotificationsTest extends WithdrawalTestSupport {

    @Autowired WithdrawalService service;
    @Autowired RecordingEmailSender mails;
    @Autowired Messages messages;

    @BeforeEach
    void clearMails() { mails.clear(); }

    @AfterEach
    void restoreMails() { mails.clear(); }

    private long notices(String type, String extraWhere) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND type = '" + type + "'" + extraWhere);
    }

    private Withdrawal requestPaypal(long cents) {
        return service.request(t.tenantId(), t.adminUserId(), cents, WithdrawalMethod.PAYPAL, DestinationsTest.paypal("pagos@instituto.test"));
    }

    @Test
    void eachStepNotifiesTheInstitutionOnceAndRepeatsDoNot() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = requestPaypal(10_000);
        assertThat(notices("withdrawal.requested", " AND params->>0 = 'USD 100.00' AND params->>1 = 'USD 90.00'")).isEqualTo(1);
        service.approve(w.id(), rootId);
        service.approve(w.id(), rootId);
        assertThat(notices("withdrawal.approved", "")).isEqualTo(1);
        service.markPaid(w.id(), rootId, "PP-123");
        service.markPaid(w.id(), rootId, "PP-123");
        assertThat(notices("withdrawal.paid", " AND params->>3 = 'PP-123' AND link = '/admin/withdrawals'")).isEqualTo(1);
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
        service.request(t.tenantId(), t.adminUserId(), 10_000, WithdrawalMethod.BANK, DestinationsTest.bank("2201 3344 5566"));
        EmailMessage m = mails.sent().stream().filter(x -> x.to().equals("cobros@plataforma.test")).findFirst().orElseThrow();
        assertThat(m.subject()).contains(t.slug()).contains("USD 100.00");
        assertThat(m.body() + m.html()).doesNotContain(ACCOUNT).doesNotContain(DOCUMENT).doesNotContain("Instituto Andino");
    }

    @Test
    void noticesAndMailNeverCarryTheDestination() {
        credit(t.tenantId(), 10_000);
        Withdrawal w = service.request(t.tenantId(), t.adminUserId(), 10_000, WithdrawalMethod.BANK, DestinationsTest.bank("2201 3344 5566"));
        service.approve(w.id(), rootId);
        service.markPaid(w.id(), rootId, "TRF-0001");
        assertThat(notices("withdrawal.requested", "") + notices("withdrawal.approved", "") + notices("withdrawal.paid", "")).isEqualTo(3);
        assertThat(superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND (params::text LIKE '%" + ACCOUNT
                + "%' OR params::text LIKE '%" + DOCUMENT + "%')")).isZero();
        assertThat(mails.sent()).allSatisfy(m -> assertThat(m.body()).doesNotContain(ACCOUNT).doesNotContain(DOCUMENT));
    }

    @Test
    void aFailingMailNeverUndoesTheTransition() {
        settings.update(rootId, Map.of(SettingKeys.BILLING_CONTACT_EMAIL, "cobros@plataforma.test"));
        mails.failing(true);
        credit(t.tenantId(), 10_000);
        Withdrawal w = requestPaypal(10_000);
        assertThat(withdrawals.byId(w.id()).orElseThrow().status()).isEqualTo(WithdrawalStatus.REQUESTED);
        assertThat(service.approve(w.id(), rootId).changed()).isTrue();
    }

    @Test
    void everyTypeHasItsTextsInBothLanguages() {
        for (String type : List.of("requested", "approved", "paid", "rejected")) {
            for (Locale locale : List.of(Locale.forLanguageTag("es"), Locale.ENGLISH)) {
                for (String part : List.of("title", "body", "email.subject", "email.body", "pref.label", "pref.description")) {
                    String key = "notification.withdrawal." + type + "." + part;
                    assertThat(messages.get(locale, key, "USD 1.00", "USD 0.90", "2026-10-14", "X")).as(key + " " + locale).isNotEqualTo(key);
                }
            }
        }
        for (Locale locale : List.of(Locale.forLanguageTag("es"), Locale.ENGLISH)) {
            for (String part : List.of("subject", "preheader", "heading", "body", "method", "footer")) {
                String key = "mail.withdrawal-requested." + part;
                assertThat(messages.get(locale, key, "slug", "USD 1.00", "USD 0.90", 24)).as(key + " " + locale).isNotEqualTo(key);
            }
        }
    }
}
