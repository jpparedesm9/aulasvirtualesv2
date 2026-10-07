package cloud.aulasvirtuales.lms.storage.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.storage.internal.BucketCorsPreparer;
import cloud.aulasvirtuales.lms.storage.internal.StorageConfigProvider;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3Client;

class PlatformStoragePrepareFailureTest extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;
    @Autowired PlatformSettings settings;
    @Autowired StorageConfigProvider config;
    @MockitoBean BucketCorsPreparer preparer;

    @Test
    void connectionLevelFailuresAreAuditedAndReportedAs422() throws Exception {
        String token = JsonPath.read(mvc.post().uri("/api/auth/login").header("Host", "aulasvirtuales.cloud").contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"root@aulasvirtuales.cloud\",\"password\":\"RootPassw0rd!\"}").exchange().getResponse().getContentAsString(), "$.accessToken");
        when(preparer.prepare(any(S3Client.class), anyString(), anyString())).thenThrow(SdkClientException.create("boom"));

        assertThat(mvc.post().uri("/api/platform/settings/storage/prepare").header("Host", "aulasvirtuales.cloud")
                .header("Authorization", "Bearer " + token)).hasStatus(422);

        assertThat(settings.recentAudit(10)).anySatisfy(a -> {
            assertThat(a.action()).isEqualTo("storage.prepare_bucket");
            assertThat(a.detail()).startsWith("failed").doesNotContain(config.current().secretKey()).doesNotContain("boom");
        });
    }
}
