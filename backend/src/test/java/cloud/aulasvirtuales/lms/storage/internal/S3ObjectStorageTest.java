package cloud.aulasvirtuales.lms.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import org.junit.jupiter.api.Test;

class S3ObjectStorageTest {

    @Test
    void publicUrlUsesEffectiveConfigWithoutBuildingS3Clients() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(new StorageProperties("http://x", "us-east-1", "b", "k", "", true, "https://cdn.example.com", 1L, true));
        S3Clients clients = mock(S3Clients.class);

        assertThat(new S3ObjectStorage(clients, config, "http://localhost:8080/api/public/files").publicUrl("k")).isEqualTo("https://cdn.example.com/k");
        verifyNoInteractions(clients);
    }

    @Test
    void publicUrlFallsBackToTheBackendRouteWithoutAPublicBaseUrl() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(new StorageProperties("https://s3.example", "us-east-1", "b", "k", "", true, "", 1L, true));
        S3Clients clients = mock(S3Clients.class);

        assertThat(new S3ObjectStorage(clients, config, "http://localhost:8080/api/public/files").publicUrl("t/a/pub/2026/b"))
                .isEqualTo("http://localhost:8080/api/public/files/t/a/pub/2026/b");
        verifyNoInteractions(clients);
    }

    @Test
    void publicUrlFallbackIgnoresATrailingSlashAndABlankPublicBaseUrl() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(new StorageProperties("https://s3.example", "us-east-1", "b", "k", "", true, "   ", 1L, true));

        assertThat(new S3ObjectStorage(mock(S3Clients.class), config, "http://localhost:8080/api/public/files/").publicUrl("t/a/pub/2026/b"))
                .isEqualTo("http://localhost:8080/api/public/files/t/a/pub/2026/b");
    }

    @Test
    void aConfiguredPublicBaseUrlStillWins() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(new StorageProperties("https://s3.example", "us-east-1", "b", "k", "", true,
                "https://s3.aulasvirtuales.cloud", 1L, true));

        assertThat(new S3ObjectStorage(mock(S3Clients.class), config, "http://localhost:8080/api/public/files").publicUrl("t/a/pub/2026/b"))
                .isEqualTo("https://s3.aulasvirtuales.cloud/t/a/pub/2026/b");
    }

    @Test
    void presignedDownloadCarriesTheContentDisposition() {
        StorageConfigProvider config = mock(StorageConfigProvider.class);
        when(config.current()).thenReturn(new StorageProperties("https://s3.example.invalid", "us-east-1", "b", "k", "secret-12345", true, "", 1L, true));
        S3ObjectStorage storage = new S3ObjectStorage(new S3Clients(config), config, "http://localhost:8080/api/public/files");

        String url = storage.presignGet("t/x/prv/2026/a", Duration.ofMinutes(5), "attachment; filename=\"a.svg\"");

        assertThat(url).contains("response-content-disposition=attachment");
        assertThat(url).contains("a.svg");
    }

    private S3Client s3;

    private S3ObjectStorage withMockedS3() {
        s3 = mock(S3Client.class);
        StorageProperties props = new StorageProperties("http://x", "us-east-1", "main", "k", "s", true, "", 1L, false);
        S3Clients clients = mock(S3Clients.class);
        when(clients.requireConfigured()).thenReturn(new S3Clients.Holder(props, s3, null));
        return new S3ObjectStorage(clients, mock(StorageConfigProvider.class), "http://localhost:8080/api/public/files");
    }

    private static S3Exception s3Error(int status, String code) {
        return (S3Exception) S3Exception.builder().statusCode(status).awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).build();
    }

    @Test
    void crossBucketCopyRefusalsBecomeCopyUnsupportedButMissingKeysDoNot() {
        S3ObjectStorage storage = withMockedS3();
        when(s3.copyObject(any(CopyObjectRequest.class))).thenThrow(s3Error(501, "NotImplemented"));
        assertThatThrownBy(() -> storage.copyObject("inbox", "a", "b", "video/mp4")).isInstanceOf(ObjectStorage.CopyUnsupportedException.class);

        when(s3.copyObject(any(CopyObjectRequest.class))).thenThrow(s3Error(400, "InvalidRequest"));
        assertThatThrownBy(() -> storage.copyObject("inbox", "a", "b", "video/mp4")).isInstanceOf(ObjectStorage.CopyUnsupportedException.class);

        when(s3.copyObject(any(CopyObjectRequest.class))).thenThrow(s3Error(404, "NoSuchKey"));
        assertThatThrownBy(() -> storage.copyObject("inbox", "a", "b", "video/mp4")).isInstanceOf(S3Exception.class);
    }

    @Test
    void anotherBadRequestIsNotTreatedAsUnsupportedSoItNeverTriggersTheDownloadFallback() {
        S3ObjectStorage storage = withMockedS3();
        for (String code : new String[]{"InvalidArgument", "NoSuchKey", "AccessDenied"}) {
            when(s3.copyObject(any(CopyObjectRequest.class))).thenThrow(s3Error(400, code));
            assertThatThrownBy(() -> storage.copyObject("inbox", "a", "b", "video/mp4")).as(code).isInstanceOf(S3Exception.class)
                    .isNotInstanceOf(ObjectStorage.CopyUnsupportedException.class);
        }
    }

    @Test
    void copyObjectReplacesMetadataWithTheAssetContentTypeIntoTheMainBucket() {
        S3ObjectStorage storage = withMockedS3();
        storage.copyObject("inbox", "src/key.mp4", "t/x/prv/2026/id", "video/mp4");
        org.mockito.ArgumentCaptor<CopyObjectRequest> captor = org.mockito.ArgumentCaptor.forClass(CopyObjectRequest.class);
        verify(s3).copyObject(captor.capture());
        CopyObjectRequest r = captor.getValue();
        assertThat(r.metadataDirective()).isEqualTo(software.amazon.awssdk.services.s3.model.MetadataDirective.REPLACE);
        assertThat(r.contentType()).isEqualTo("video/mp4");
        assertThat(r.sourceBucket()).isEqualTo("inbox");
        assertThat(r.sourceKey()).isEqualTo("src/key.mp4");
        assertThat(r.destinationBucket()).isEqualTo("main");
        assertThat(r.destinationKey()).isEqualTo("t/x/prv/2026/id");
    }

    @Test
    void headObjectTreatsOnlyNotFoundAsAbsentAndLetsOtherErrorsThrough() {
        S3ObjectStorage storage = withMockedS3();
        when(s3.headObject(any(software.amazon.awssdk.services.s3.model.HeadObjectRequest.class))).thenThrow(s3Error(404, "NotFound"));
        assertThat(storage.headObject("inbox", "k")).isEmpty();

        when(s3.headObject(any(software.amazon.awssdk.services.s3.model.HeadObjectRequest.class))).thenThrow(s3Error(403, "Forbidden"));
        assertThatThrownBy(() -> storage.headObject("inbox", "k")).isInstanceOf(S3Exception.class);

        when(s3.headObject(any(software.amazon.awssdk.services.s3.model.HeadObjectRequest.class))).thenThrow(s3Error(500, "InternalError"));
        assertThatThrownBy(() -> storage.headObject("inbox", "k")).isInstanceOf(S3Exception.class);
    }

    /** An object that is gone is "does not exist" (the caller turns it into a 404); any other store error shows as it is. */
    @Test
    void readOfAMissingKeyIsMissingObjectButOtherErrorsThrowAsIs() {
        S3ObjectStorage storage = withMockedS3();
        when(s3.getObject(any(software.amazon.awssdk.services.s3.model.GetObjectRequest.class))).thenThrow(s3Error(404, "NoSuchKey"));
        assertThatThrownBy(() -> storage.read("k")).isInstanceOf(ObjectStorage.MissingObjectException.class);

        when(s3.getObject(any(software.amazon.awssdk.services.s3.model.GetObjectRequest.class))).thenThrow(s3Error(403, "AccessDenied"));
        assertThatThrownBy(() -> storage.read("k")).isInstanceOf(S3Exception.class).isNotInstanceOf(ObjectStorage.MissingObjectException.class);

        when(s3.getObject(any(software.amazon.awssdk.services.s3.model.GetObjectRequest.class))).thenThrow(s3Error(500, "InternalError"));
        assertThatThrownBy(() -> storage.read("k")).isInstanceOf(S3Exception.class);
    }

    @Test
    void listKeysFollowsContinuationTokens() {
        S3ObjectStorage storage = withMockedS3();
        when(s3.listObjectsV2(any(ListObjectsV2Request.class)))
                .thenReturn(ListObjectsV2Response.builder().contents(S3Object.builder().key("t/x/scorm/p/a.html").build(),
                        S3Object.builder().key("t/x/scorm/p/b.js").build()).isTruncated(true).nextContinuationToken("next-1").build())
                .thenReturn(ListObjectsV2Response.builder().contents(S3Object.builder().key("t/x/scorm/p/c/d.png").build()).isTruncated(false).build());

        assertThat(storage.listKeys("t/x/scorm/p/")).containsExactly("t/x/scorm/p/a.html", "t/x/scorm/p/b.js", "t/x/scorm/p/c/d.png");

        ArgumentCaptor<ListObjectsV2Request> captor = ArgumentCaptor.forClass(ListObjectsV2Request.class);
        verify(s3, times(2)).listObjectsV2(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(r -> {
            assertThat(r.bucket()).isEqualTo("main");
            assertThat(r.prefix()).isEqualTo("t/x/scorm/p/");
        });
        assertThat(captor.getAllValues().get(0).continuationToken()).isNull();
        assertThat(captor.getAllValues().get(1).continuationToken()).isEqualTo("next-1");
    }

    @Test
    void listKeysOfAnEmptyPrefixIsEmpty() {
        S3ObjectStorage storage = withMockedS3();
        when(s3.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(ListObjectsV2Response.builder().isTruncated(false).build());
        assertThat(storage.listKeys("t/x/scorm/none/")).isEmpty();
    }

    /** An empty prefix would list (and whoever deletes what is listed would delete) the whole bucket: only a folder ({@code …/}) is accepted. */
    @Test
    void listKeysRefusesABlankOrNonFolderPrefix() {
        S3ObjectStorage storage = withMockedS3();
        for (String prefix : new String[]{null, "", "   ", "/", "t/x/scorm/p"}) {
            assertThatThrownBy(() -> storage.listKeys(prefix)).as(String.valueOf(prefix)).isInstanceOf(IllegalArgumentException.class);
        }
        verify(s3, never()).listObjectsV2(any(ListObjectsV2Request.class));
    }

    @Test
    void deleteAllSendsBatchesOf1000() {
        S3ObjectStorage storage = withMockedS3();
        when(s3.deleteObjects(any(DeleteObjectsRequest.class))).thenReturn(DeleteObjectsResponse.builder().build());
        List<String> keys = IntStream.range(0, 2500).mapToObj(i -> "t/x/scorm/p/f" + i).toList();

        storage.deleteAll(keys);

        ArgumentCaptor<DeleteObjectsRequest> captor = ArgumentCaptor.forClass(DeleteObjectsRequest.class);
        verify(s3, times(3)).deleteObjects(captor.capture());
        assertThat(captor.getAllValues()).extracting(r -> r.delete().objects().size()).containsExactly(1000, 1000, 500);
        assertThat(captor.getAllValues()).allSatisfy(r -> assertThat(r.bucket()).isEqualTo("main"));
        assertThat(captor.getAllValues().stream().flatMap(r -> r.delete().objects().stream()).map(ObjectIdentifier::key).toList())
                .containsExactlyElementsOf(keys);
    }

    @Test
    void deleteAllOfNothingCallsNothing() {
        S3ObjectStorage storage = withMockedS3();
        storage.deleteAll(List.of());
        verify(s3, never()).deleteObjects(any(DeleteObjectsRequest.class));
    }

    /** {@code DeleteObjects} answers 200 even if some key fails: that failure propagates, it is not swallowed. */
    @Test
    void deleteAllPropagatesAPerKeyErrorAndAStoreFailure() {
        S3ObjectStorage storage = withMockedS3();
        when(s3.deleteObjects(any(DeleteObjectsRequest.class))).thenReturn(DeleteObjectsResponse.builder()
                .errors(S3Error.builder().key("t/x/scorm/p/a").code("AccessDenied").message("denied").build()).build());
        assertThatThrownBy(() -> storage.deleteAll(List.of("t/x/scorm/p/a", "t/x/scorm/p/b"))).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("t/x/scorm/p/a").hasMessageContaining("AccessDenied");

        when(s3.deleteObjects(any(DeleteObjectsRequest.class))).thenThrow(s3Error(500, "InternalError"));
        assertThatThrownBy(() -> storage.deleteAll(List.of("t/x/scorm/p/a"))).isInstanceOf(S3Exception.class);
    }

    @Test
    void putStreamOfKnownSmallSizeIsASinglePut() {
        S3ObjectStorage storage = withMockedS3();
        storage.putStream("k", "video/mp4", new ByteArrayInputStream(new byte[100]), 100);
        verify(s3).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        verify(s3, never()).createMultipartUpload(any(CreateMultipartUploadRequest.class));
    }

    @Test
    void putStreamOfUnknownSizeUsesMultipartAndCompletesIt() {
        S3ObjectStorage storage = withMockedS3();
        when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class))).thenReturn(CreateMultipartUploadResponse.builder().uploadId("u1").build());
        when(s3.uploadPart(any(UploadPartRequest.class), any(RequestBody.class))).thenReturn(UploadPartResponse.builder().eTag("e").build());
        int size = S3ObjectStorage.PART_BYTES * 2 + 10;

        storage.putStream("k", "video/mp4", new ByteArrayInputStream(new byte[size]), -1);

        verify(s3, times(3)).uploadPart(any(UploadPartRequest.class), any(RequestBody.class));
        verify(s3).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
        verify(s3, never()).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
    }

    @Test
    void putStreamAbortsTheMultipartUploadWhenTheStreamFailsMidWay() {
        S3ObjectStorage storage = withMockedS3();
        when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class))).thenReturn(CreateMultipartUploadResponse.builder().uploadId("u1").build());
        when(s3.uploadPart(any(UploadPartRequest.class), any(RequestBody.class))).thenReturn(UploadPartResponse.builder().eTag("e").build());
        InputStream failing = new InputStream() {
            int served;
            @Override public int read() throws IOException { return read(new byte[1], 0, 1); }
            @Override public int read(byte[] b, int off, int len) throws IOException {
                if (served >= S3ObjectStorage.PART_BYTES + 5) throw new IOException("cap");
                int n = Math.min(len, S3ObjectStorage.PART_BYTES + 5 - served);
                served += n;
                return n;
            }
        };

        assertThatThrownBy(() -> storage.putStream("k", "video/mp4", failing, -1)).isInstanceOf(java.io.UncheckedIOException.class);
        verify(s3).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
        verify(s3, never()).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
    }
}
