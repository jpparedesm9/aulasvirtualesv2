package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetBucketPolicyRequest;
import software.amazon.awssdk.services.s3.model.GetBucketPolicyResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

class BucketInitializerTest {

    S3Client s3;
    BucketInitializer init;

    @BeforeEach
    void setUp() {
        s3 = mock(S3Client.class);
        init = new BucketInitializer(s3, new StorageProperties("http://x", "us-east-1", "b", "k", "s", true, "", 1L, true));
    }

    private static S3Exception noPolicy() {
        return (S3Exception) S3Exception.builder().statusCode(404).message("NoSuchBucketPolicy").build();
    }

    @Test
    void missingBucketIsCreatedWithScopedPublicPolicy() {
        when(s3.headBucket(any(HeadBucketRequest.class))).thenThrow(NoSuchBucketException.builder().build());
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(noPolicy());

        init.run(null);

        verify(s3).createBucket(any(CreateBucketRequest.class));
        ArgumentCaptor<PutBucketPolicyRequest> policy = ArgumentCaptor.forClass(PutBucketPolicyRequest.class);
        verify(s3).putBucketPolicy(policy.capture());
        org.assertj.core.api.Assertions.assertThat(policy.getValue().policy())
                .contains("arn:aws:s3:::b/t/*/pub/*").doesNotContain("/t/*\"");
    }

    @Test
    void existingBucketWithoutPolicyGetsPolicyButIsNotRecreated() {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(noPolicy());

        init.run(null);

        verify(s3, never()).createBucket(any(CreateBucketRequest.class));
        verify(s3).putBucketPolicy(any(PutBucketPolicyRequest.class));
    }

    @Test
    void existingPolicyIsLeftUntouched() {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenReturn(GetBucketPolicyResponse.builder().policy("{}").build());

        init.run(null);

        verify(s3, never()).putBucketPolicy(any(PutBucketPolicyRequest.class));
    }

    @Test
    void failuresNeverEscape() {
        when(s3.headBucket(any(HeadBucketRequest.class))).thenThrow(NoSuchBucketException.builder().build());
        when(s3.createBucket(any(CreateBucketRequest.class))).thenThrow(new IllegalStateException("boom"));
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(noPolicy());
        when(s3.putBucketPolicy(any(PutBucketPolicyRequest.class))).thenThrow(S3Exception.builder().statusCode(403).build());

        assertThatCode(() -> init.run(null)).doesNotThrowAnyException();
    }

    @Test
    void alreadyOwnedBucketIsIgnored() {
        when(s3.headBucket(any(HeadBucketRequest.class))).thenThrow(NoSuchBucketException.builder().build());
        when(s3.createBucket(any(CreateBucketRequest.class))).thenThrow(BucketAlreadyOwnedByYouException.builder().build());
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(noPolicy());

        assertThatCode(() -> init.run(null)).doesNotThrowAnyException();
        verify(s3).putBucketPolicy(any(PutBucketPolicyRequest.class));
    }

    @Test
    void headBucketFailureDoesNotEscape() {
        when(s3.headBucket(any(HeadBucketRequest.class))).thenThrow(new IllegalStateException("network"));
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(new IllegalStateException("network"));

        assertThatCode(() -> init.run(null)).doesNotThrowAnyException();
    }
}
