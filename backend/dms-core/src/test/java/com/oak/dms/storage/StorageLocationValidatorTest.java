package com.oak.dms.storage;

import com.oak.dms.storage.dto.CreateStorageLocationRequest;
import com.oak.dms.storage.enums.StorageProvider;
import com.oak.dms.storage.exception.InvalidStorageLocationException;
import com.oak.dms.storage.service.impl.StorageLocationValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** QA-016: the exact payloads that were accepted (and activated) during QA are now refused. */
class StorageLocationValidatorTest {

    private final StorageLocationValidator strict = new StorageLocationValidator(false, "");

    private static CreateStorageLocationRequest s3(String endpoint, String bucket, String basePath, String credRef) {
        return new CreateStorageLocationRequest("loc", StorageProvider.S3, endpoint, "us-east-1", bucket, basePath, true, credRef);
    }

    private void refused(CreateStorageLocationRequest r, String code) {
        assertThatThrownBy(() -> strict.validate(r)).isInstanceOf(InvalidStorageLocationException.class)
                .satisfies(e -> assertThat(((InvalidStorageLocationException) e).getCode()).isEqualTo(code));
    }

    @Test
    void fileSchemeRefused() {
        refused(s3("file:///etc", "b", null, null), "STORAGE_ENDPOINT_INVALID");
    }

    @Test
    void plainHttpRefusedByDefault() {
        refused(s3("http://169.254.169.254/", "b", null, null), "STORAGE_ENDPOINT_INVALID");
    }

    @Test
    void metadataAndPrivateAddressesRefusedOverHttps() {
        refused(s3("https://169.254.169.254/", "b", null, null), "STORAGE_ENDPOINT_NOT_PUBLIC");
        refused(s3("https://127.0.0.1:9000", "b", null, null), "STORAGE_ENDPOINT_NOT_PUBLIC");
        refused(s3("https://10.1.2.3", "b", null, null), "STORAGE_ENDPOINT_NOT_PUBLIC");
        refused(s3("https://192.168.0.5", "b", null, null), "STORAGE_ENDPOINT_NOT_PUBLIC");
        refused(s3("https://[::1]/", "b", null, null), "STORAGE_ENDPOINT_NOT_PUBLIC");
        refused(s3("https://[fd00::1]/", "b", null, null), "STORAGE_ENDPOINT_NOT_PUBLIC");
    }

    @Test
    void embeddedCredentialsRefused() {
        refused(s3("https://user:pw@8.8.8.8/", "b", null, null), "STORAGE_ENDPOINT_INVALID");
    }

    @Test
    void bucketlessS3Refused() {
        refused(s3(null, null, null, null), "STORAGE_BUCKET_REQUIRED");
        refused(s3(null, "", null, null), "STORAGE_BUCKET_REQUIRED");
    }

    @Test
    void credentialRefMustBeAShortToken() {
        refused(s3(null, "bucket", null, "../../etc/passwd"), "STORAGE_CREDENTIAL_REF_INVALID");
        refused(s3(null, "bucket", null, "A B"), "STORAGE_CREDENTIAL_REF_INVALID");
        assertThatCode(() -> strict.validate(s3(null, "bucket", null, "tenant-a.s3"))).doesNotThrowAnyException();
    }

    @Test
    void basePathTraversalRefusedForObjectStores() {
        refused(s3(null, "bucket", "a/../../x", null), "STORAGE_BASE_PATH_INVALID");
    }

    @Test
    void fileSystemRefusedWithoutConfiguredRoot() {
        refused(new CreateStorageLocationRequest("loc", StorageProvider.FILE_SYSTEM, null, null, null, "/data/x", false, null),
                "STORAGE_FILESYSTEM_DISABLED");
    }

    @Test
    void fileSystemConfinedToRoot(@TempDir Path root) {
        StorageLocationValidator v = new StorageLocationValidator(false, root.toString());
        CreateStorageLocationRequest escape = new CreateStorageLocationRequest("loc", StorageProvider.FILE_SYSTEM, null, null,
                null, "../../../../etc", false, null);
        assertThatThrownBy(() -> v.validate(escape)).isInstanceOf(InvalidStorageLocationException.class);
        CreateStorageLocationRequest absolute = new CreateStorageLocationRequest("loc", StorageProvider.FILE_SYSTEM, null, null,
                null, "/etc", false, null);
        assertThatThrownBy(() -> v.validate(absolute)).isInstanceOf(InvalidStorageLocationException.class);
        assertThatCode(() -> v.validate(new CreateStorageLocationRequest("loc", StorageProvider.FILE_SYSTEM, null, null,
                null, "tenant-a/docs", false, null))).doesNotThrowAnyException();
    }

    @Test
    void awsDefaultEndpointWithValidBucketAccepted() {
        assertThatCode(() -> strict.validate(s3(null, "my-bucket", "docs/2026", "tenant-a"))).doesNotThrowAnyException();
    }

    @Test
    void localDevelopmentMayOptIntoPrivateHttpEndpoints() {
        StorageLocationValidator dev = new StorageLocationValidator(true, "");
        assertThatCode(() -> dev.validate(s3("http://seaweedfs:8333", "b", null, null))).doesNotThrowAnyException();
    }
}
