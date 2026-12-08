package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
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
    ScheduledExecutorService scheduler;

    @BeforeEach
    void setUp() {
        s3 = mock(S3Client.class);
        scheduler = mock(ScheduledExecutorService.class);
        StorageProperties props = new StorageProperties("http://x", "us-east-1", "b", "k", "s", true, "", 1L, true);
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(props);
        S3Clients clients = mock(S3Clients.class);
        when(clients.holder()).thenReturn(new S3Clients.Holder(props, s3, mock(software.amazon.awssdk.services.s3.presigner.S3Presigner.class)));
        init = new BucketInitializer(clients, config, scheduler);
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
    void providerWithoutBucketPoliciesCompletesWithoutRetry() {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(S3Exception.builder().statusCode(501).message("NotImplemented").build());

        init.run(null);

        verify(s3, never()).putBucketPolicy(any(PutBucketPolicyRequest.class));
        verify(scheduler, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }

    @Test
    void notImplementedOnPutBucketPolicyCompletesWithoutRetry() {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(noPolicy());
        when(s3.putBucketPolicy(any(PutBucketPolicyRequest.class))).thenThrow(S3Exception.builder().statusCode(501).message("NotImplemented").build());

        init.run(null);

        verify(scheduler, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 403, 405, 501})
    void anyProviderRejectionOfGetBucketPolicyEndsTheInitialisation(int status) {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(S3Exception.builder().statusCode(status).message("rejected").build());

        init.run(null);

        verify(s3, never()).putBucketPolicy(any(PutBucketPolicyRequest.class));
        verify(scheduler, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 403, 405, 501})
    void anyProviderRejectionOfPutBucketPolicyEndsTheInitialisation(int status) {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(noPolicy());
        when(s3.putBucketPolicy(any(PutBucketPolicyRequest.class))).thenThrow(S3Exception.builder().statusCode(status).message("rejected").build());

        init.run(null);

        verify(s3).putBucketPolicy(any(PutBucketPolicyRequest.class));
        verify(scheduler, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500, 502, 503, 504})
    void aTransientAnswerToGetBucketPolicyStillRetries(int status) {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(S3Exception.builder().statusCode(status).message("transient").build());

        init.run(null);

        verify(s3, never()).putBucketPolicy(any(PutBucketPolicyRequest.class));
        verify(scheduler).schedule(any(Runnable.class), eq(10L), eq(TimeUnit.SECONDS));
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500, 502, 503, 504})
    void aTransientAnswerToPutBucketPolicyStillRetries(int status) {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(noPolicy());
        when(s3.putBucketPolicy(any(PutBucketPolicyRequest.class))).thenThrow(S3Exception.builder().statusCode(status).message("transient").build());

        init.run(null);

        verify(scheduler).schedule(any(Runnable.class), eq(10L), eq(TimeUnit.SECONDS));
    }

    @Test
    void aNetworkFailureStillRetries() {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(SdkClientException.create("connection reset"));

        init.run(null);

        verify(scheduler).schedule(any(Runnable.class), eq(10L), eq(TimeUnit.SECONDS));
    }

    @Test
    void a404OnGetStillWritesThePolicy() {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(noPolicy());

        init.run(null);

        verify(s3).putBucketPolicy(any(PutBucketPolicyRequest.class));
        verify(scheduler, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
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

    @Test
    void successOnFirstAttemptSchedulesNoRetry() {
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenReturn(GetBucketPolicyResponse.builder().policy("{}").build());

        init.run(null);

        verify(scheduler, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }

    @Test
    void failureSchedulesRetryWithBackoffUntilItSucceeds() {
        when(s3.headBucket(any(HeadBucketRequest.class)))
                .thenThrow(new IllegalStateException("caddy aun sin certificado"))   // startup
                .thenThrow(new IllegalStateException("caddy aun sin certificado"))   // retry 1
                .thenReturn(null);                                                     // retry 2 (head OK)
        when(s3.getBucketPolicy(any(GetBucketPolicyRequest.class))).thenThrow(noPolicy());

        init.run(null);
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(task.capture(), eq(10L), eq(TimeUnit.SECONDS));

        task.getValue().run();   // retry 1: fails, schedules retry 2 in 30 s
        verify(scheduler).schedule(task.capture(), eq(30L), eq(TimeUnit.SECONDS));

        task.getValue().run();   // retry 2: head OK, policy applied
        verify(s3).putBucketPolicy(any(PutBucketPolicyRequest.class));
        verify(scheduler, times(2)).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));   // no more retries
    }

    @Test
    void backoffGrowsThenStaysAtFiveMinutesAndStopsAfterMaxRetries() {
        assertThat(BucketInitializer.delaySeconds(1)).isEqualTo(10);
        assertThat(BucketInitializer.delaySeconds(2)).isEqualTo(30);
        assertThat(BucketInitializer.delaySeconds(3)).isEqualTo(60);
        assertThat(BucketInitializer.delaySeconds(4)).isEqualTo(300);
        assertThat(BucketInitializer.delaySeconds(BucketInitializer.MAX_RETRIES)).isEqualTo(300);

        when(s3.headBucket(any(HeadBucketRequest.class))).thenThrow(new IllegalStateException("down"));
        init.run(null);
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        for (int i = 1; i <= BucketInitializer.MAX_RETRIES; i++) {
            verify(scheduler, atLeastOnce()).schedule(task.capture(), anyLong(), any(TimeUnit.class));
            task.getValue().run();
        }
        verify(scheduler, times(BucketInitializer.MAX_RETRIES)).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }

    @Test
    void unconfiguredStorageSchedulesAWaitWithoutTouchingS3() {
        StorageConfigProvider none = mock(StorageConfigProvider.class);
        when(none.current()).thenReturn(new StorageProperties("", "us-east-1", "b", "", "", true, "", 1L, true));
        BucketInitializer waiting = new BucketInitializer(mock(S3Clients.class), none, scheduler);

        waiting.run(null);

        verify(scheduler).schedule(any(Runnable.class), org.mockito.ArgumentMatchers.eq(60L), org.mockito.ArgumentMatchers.eq(java.util.concurrent.TimeUnit.SECONDS));
        verify(s3, never()).headBucket(any(HeadBucketRequest.class));
    }

    @Test
    void keysWithoutAnEndpointNeverTouchS3() {
        StorageProperties props = new StorageProperties("", "us-east-1", "b", "k", "s", true, "", 1L, true);
        StorageConfigProvider keysOnly = mock(StorageConfigProvider.class);
        when(keysOnly.current()).thenReturn(props);
        S3Clients clients = mock(S3Clients.class);
        when(clients.holder()).thenReturn(new S3Clients.Holder(props, s3,mock(software.amazon.awssdk.services.s3.presigner.S3Presigner.class)));
        BucketInitializer waiting = new BucketInitializer(clients, keysOnly, scheduler);

        waiting.run(null);

        verify(s3, never()).headBucket(any(HeadBucketRequest.class));
        verify(s3, never()).createBucket(any(CreateBucketRequest.class));
        verify(scheduler).schedule(any(Runnable.class), eq(60L), eq(TimeUnit.SECONDS));
    }

    @Test
    void withTheBackgroundRetryOffAFailedAttemptSchedulesNothing() {
        StorageConfigProvider none = mock(StorageConfigProvider.class);
        when(none.current()).thenReturn(new StorageProperties("", "us-east-1", "b", "", "", true, "", 1L, true));
        new BucketInitializer(mock(S3Clients.class), none, scheduler, false).run(null);

        when(s3.headBucket(any(HeadBucketRequest.class))).thenThrow(new IllegalStateException("down"));
        StorageProperties props = new StorageProperties("http://x", "us-east-1", "b", "k", "s", true, "", 1L, true);
        StorageConfigProvider configured = mock(StorageConfigProvider.class);
        when(configured.current()).thenReturn(props);
        S3Clients clients = mock(S3Clients.class);
        when(clients.holder()).thenReturn(new S3Clients.Holder(props, s3, mock(software.amazon.awssdk.services.s3.presigner.S3Presigner.class)));
        new BucketInitializer(clients, configured, scheduler, false).run(null);

        verify(s3).headBucket(any(HeadBucketRequest.class));   // the startup attempt still runs once
        verify(scheduler, never()).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }
}
