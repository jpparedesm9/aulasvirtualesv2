package cloud.aulasvirtuales.lms.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.BillingProfileService.Listing;
import cloud.aulasvirtuales.lms.billing.internal.BillingProfileService.Profile;
import cloud.aulasvirtuales.lms.billing.internal.BillingProfileService.ProfileData;
import cloud.aulasvirtuales.lms.billing.internal.BillingProfileService.Scope;
import cloud.aulasvirtuales.lms.settings.SecretBox;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

/** Lo que la API no deja ver: un perfil que ya no se descifra no rompe la lista, y sin clave maestra no se guarda nada. */
class BillingProfileServiceTest extends BillingTestSupport {

    private static final ProfileData DATA = new ProfileData("CEDULA", "1710034065", "Maria Zambrano", "Av. Siempre Viva 742", "0991234567", "maria@pagador.test");

    @Autowired BillingProfileService service;
    @Autowired BillingProfileStore store;
    @Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager txManager;

    @Test
    void unreadableRowIsSkipped() {
        Profile broken = service.create(t.tenantId(), t.adminUserId(), Scope.INSTITUTION, "Rota", DATA, false, true);
        Profile kept = service.create(t.tenantId(), t.adminUserId(), Scope.INSTITUTION, "Buena", DATA, false, true);
        superuser("UPDATE billing_profile SET data_enc = overlay(data_enc placing '\\x00'::bytea from 20 for 1) WHERE id = '" + broken.id() + "'");
        // y uno copiado de otra fila: el contexto del cifrado lleva el id, así que tampoco se abre
        Profile copied = service.create(t.tenantId(), t.adminUserId(), Scope.INSTITUTION, "Copiada", DATA, false, true);
        superuser("UPDATE billing_profile SET data_enc = (SELECT data_enc FROM billing_profile WHERE id = '" + kept.id() + "') WHERE id = '" + copied.id() + "'");

        Listing listing = service.list(t.tenantId(), t.adminUserId(), Scope.INSTITUTION);

        assertThat(listing.profiles()).extracting(Profile::id).containsExactly(kept.id());
        assertThat(listing.profiles().get(0).data()).isEqualTo(DATA);
        assertThat(listing.canSave()).isTrue();
    }

    @Test
    void withoutMasterKeyCannotSave() {
        service.create(t.tenantId(), t.adminUserId(), Scope.INSTITUTION, null, DATA, false, true);
        SecretBox keyless = new SecretBox() {
            @Override public boolean available() { return false; }
            @Override public byte[] seal(String context, String plaintext) { throw new IllegalStateException("sin clave"); }
            @Override public String open(String context, byte[] sealed) { throw new IllegalStateException("sin clave"); }
        };
        BillingProfileService noKey = new BillingProfileService(store, keyless, json, txManager);

        Listing listing = noKey.list(t.tenantId(), t.adminUserId(), Scope.INSTITUTION);
        assertThat(listing.canSave()).isFalse();
        assertThat(listing.profiles()).isEmpty();
        assertThat(listing.max()).isEqualTo(5);
        assertThatThrownBy(() -> noKey.create(t.tenantId(), t.adminUserId(), Scope.INSTITUTION, null, DATA, false, true))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.BILLING_PROFILE_UNAVAILABLE));
        java.util.UUID id = service.list(t.tenantId(), t.adminUserId(), Scope.INSTITUTION).profiles().get(0).id();
        assertThatThrownBy(() -> noKey.update(t.tenantId(), t.adminUserId(), id, null, DATA, false))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.BILLING_PROFILE_UNAVAILABLE));
        assertThat(superuserCount("SELECT count(*) FROM billing_profile WHERE tenant_id = '" + t.tenantId() + "'")).isEqualTo(1);
    }
}
