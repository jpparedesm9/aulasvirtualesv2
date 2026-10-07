package cloud.aulasvirtuales.lms.tenancy.internal;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ReservedSlugsConfigTest extends AbstractIntegrationTest {

    @Autowired SlugPolicy policy;

    @Test
    void adminApiAndS3AreReservedInTheRealConfiguration() {
        for (String slug : new String[] {"admin-api", "s3", "api"}) {
            assertThatThrownBy(() -> policy.validate(slug)).as(slug).isInstanceOf(DomainException.class);
        }
    }
}
