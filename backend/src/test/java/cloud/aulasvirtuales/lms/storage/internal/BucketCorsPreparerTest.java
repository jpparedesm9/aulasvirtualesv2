package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.PutBucketCorsResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

class BucketCorsPreparerTest {

    final BucketCorsPreparer preparer = new BucketCorsPreparer();
    final S3Client s3 = mock(S3Client.class);

    @Test
    void appliesThePlatformOriginsFirst() {
        assertThat(preparer.prepare(s3, "b", "aulasvirtuales.cloud")).isEqualTo("specific");

        ArgumentCaptor<PutBucketCorsRequest> c = ArgumentCaptor.forClass(PutBucketCorsRequest.class);
        verify(s3).putBucketCors(c.capture());
        assertThat(c.getValue().bucket()).isEqualTo("b");
        var rule = c.getValue().corsConfiguration().corsRules().get(0);
        assertThat(rule.allowedOrigins()).containsExactly("https://aulasvirtuales.cloud", "https://*.aulasvirtuales.cloud");
        assertThat(rule.allowedMethods()).containsExactlyInAnyOrder("PUT", "GET", "HEAD");
    }

    @Test
    void fallsBackToWildcardWhenTheProviderRejectsThePatterns() {
        when(s3.putBucketCors(any(PutBucketCorsRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(400).build())
                .thenReturn(PutBucketCorsResponse.builder().build());

        assertThat(preparer.prepare(s3, "b", "x.cloud")).isEqualTo("wildcard");

        ArgumentCaptor<PutBucketCorsRequest> c = ArgumentCaptor.forClass(PutBucketCorsRequest.class);
        verify(s3, times(2)).putBucketCors(c.capture());
        List<String> last = c.getAllValues().get(1).corsConfiguration().corsRules().get(0).allowedOrigins();
        assertThat(last).containsExactly("*");
    }

    @Test
    void otherProviderErrorsPropagate() {
        when(s3.putBucketCors(any(PutBucketCorsRequest.class))).thenThrow(S3Exception.builder().statusCode(501).build());
        assertThatThrownBy(() -> preparer.prepare(s3, "b", "x.cloud")).isInstanceOf(S3Exception.class);
    }
}
