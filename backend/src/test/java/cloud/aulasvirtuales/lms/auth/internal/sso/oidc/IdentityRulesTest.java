package cloud.aulasvirtuales.lms.auth.internal.sso.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jwt.JWTClaimsSet;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class IdentityRulesTest {

    static final String ORG_TENANT = "6f1c2d3e-4a5b-4c6d-8e7f-0a1b2c3d4e5f";
    static final String PERSONAL_TENANT = "9188040d-6c67-4c5b-b112-36a304b66dad";

    static JWTClaimsSet.Builder google() {
        return new JWTClaimsSet.Builder().subject("1101").claim("email", "maria@colegio.edu.ec").claim("email_verified", true);
    }

    static JWTClaimsSet.Builder microsoft(String tid) {
        return new JWTClaimsSet.Builder().subject("pairwise").claim("tid", tid).claim("oid", "oid-1");
    }

    static void assertFailed(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(SsoFailure.class, e -> assertThat(e.code()).isEqualTo("failed"));
    }

    @Test
    void googleUnverifiedEmailFails() {
        assertFailed(() -> IdentityRules.emailFor("google", google().claim("email_verified", false).build()));
        assertFailed(() -> IdentityRules.emailFor("google", google().claim("email_verified", null).build()));
        assertFailed(() -> IdentityRules.emailFor("google", google().claim("email_verified", "true").build()));
        assertFailed(() -> IdentityRules.emailFor("google", google().claim("email", null).build()));
    }

    @Test
    void googleWithHostedDomainIsManaged() {
        VerifiedIdentity managed = IdentityRules.identityFor("google", google().claim("hd", "Colegio.edu.ec").claim("name", "María").build());
        assertThat(managed).isEqualTo(new VerifiedIdentity("google", "1101", "maria@colegio.edu.ec", true, "colegio.edu.ec", "María"));

        VerifiedIdentity personal = IdentityRules.identityFor("google", google().build());
        assertThat(personal.managed()).isFalse();
        assertThat(personal.hostedDomain()).isNull();
        assertThat(personal.name()).isNull();
    }

    @Test
    void googleWithoutSubjectFails() {
        assertFailed(() -> IdentityRules.identityFor("google", google().subject(null).build()));
    }

    @Test
    void microsoftOrganizationWithoutEdovUsesPreferredUsername() {
        JWTClaimsSet claims = microsoft(ORG_TENANT).claim("email", "boss@elsewhere.com").claim("preferred_username", "Ana@Colegio.edu.ec").build();
        assertThat(IdentityRules.emailFor("microsoft", claims)).isEqualTo("ana@colegio.edu.ec");

        JWTClaimsSet notVerified = microsoft(ORG_TENANT).claim("email", "boss@elsewhere.com").claim("xms_edov", false)
                .claim("preferred_username", "ana@colegio.edu.ec").build();
        assertThat(IdentityRules.emailFor("microsoft", notVerified)).isEqualTo("ana@colegio.edu.ec");
    }

    @Test
    void microsoftOrganizationWithEdovUsesEmail() {
        JWTClaimsSet claims = microsoft(ORG_TENANT).claim("email", "ana.perez@colegio.edu.ec").claim("xms_edov", true)
                .claim("preferred_username", "ana@colegio.onmicrosoft.com").build();
        assertThat(IdentityRules.emailFor("microsoft", claims)).isEqualTo("ana.perez@colegio.edu.ec");

        VerifiedIdentity id = IdentityRules.identityFor("microsoft", claims);
        assertThat(id.subject()).isEqualTo(ORG_TENANT + ":oid-1");
        assertThat(id.managed()).isTrue();
        assertThat(id.hostedDomain()).isNull();
    }

    @Test
    void microsoftPersonalIsNotManaged() {
        VerifiedIdentity id = IdentityRules.identityFor("microsoft", microsoft(PERSONAL_TENANT).claim("email", "ana@outlook.com").build());
        assertThat(id.managed()).isFalse();
        assertThat(id.email()).isEqualTo("ana@outlook.com");
        assertThat(id.subject()).isEqualTo(PERSONAL_TENANT + ":oid-1");

        assertThat(IdentityRules.emailFor("microsoft", microsoft(PERSONAL_TENANT).claim("preferred_username", "ana@hotmail.com").build()))
                .isEqualTo("ana@hotmail.com");
    }

    @Test
    void microsoftWithoutTenantOrObjectIdFails() {
        assertFailed(() -> IdentityRules.identityFor("microsoft", microsoft(ORG_TENANT).claim("oid", null).claim("preferred_username", "a@b.ec").build()));
        assertFailed(() -> IdentityRules.identityFor("microsoft", microsoft(ORG_TENANT).claim("tid", null).claim("preferred_username", "a@b.ec").build()));
        assertFailed(() -> IdentityRules.emailFor("microsoft", microsoft(ORG_TENANT).build()));
    }

    @Test
    void emailIsLowercasedAndTrimmed() {
        assertThat(IdentityRules.emailFor("google", google().claim("email", "  Maria@Colegio.EDU.ec ").build())).isEqualTo("maria@colegio.edu.ec");
    }

    @Test
    void malformedEmailsAndUnknownProvidersFail() {
        for (String bad : new String[] {"", "   ", "sin-arroba", "@colegio.edu.ec", "maria@", "ma ria@colegio.edu.ec"}) {
            assertFailed(() -> IdentityRules.emailFor("google", google().claim("email", bad).build()));
        }
        assertFailed(() -> IdentityRules.emailFor("github", google().build()));
    }

    @Test
    void identityNeverPrintsTheFullEmail() {
        VerifiedIdentity id = new VerifiedIdentity("google", "1101", "maria@colegio.edu.ec", false, null, "María");
        assertThat(id.toString()).doesNotContain("maria@").contains("m***@colegio.edu.ec");
        assertThat(VerifiedIdentity.mask("maria@colegio.edu.ec")).isEqualTo("m***@colegio.edu.ec");
    }
}
