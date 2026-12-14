package com.oak.dms.storage;

import com.oak.dms.audit.service.AuditService;
import com.oak.dms.security.auth.TenantContext;
import com.oak.dms.storage.dto.CreateStorageLocationRequest;
import com.oak.dms.storage.enums.StorageProvider;
import com.oak.dms.storage.exception.InvalidStorageLocationException;
import com.oak.dms.storage.exception.StorageUploadException;
import com.oak.dms.storage.helper.StorageLocationMapper;
import com.oak.dms.storage.repository.StorageLocationRepository;
import com.oak.dms.storage.service.ObjectStorageService;
import com.oak.dms.storage.service.ObjectStorageServiceFactory;
import com.oak.dms.storage.service.impl.StorageLocationServiceImpl;
import com.oak.dms.storage.service.impl.StorageLocationValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA-016: a location that cannot be written to is never saved, so it can never break a tenant's uploads. */
class StorageLocationProbeTest {

    private final StorageLocationRepository repository = mock(StorageLocationRepository.class);
    private final ObjectStorageServiceFactory factory = mock(ObjectStorageServiceFactory.class);
    private final ObjectStorageService adapter = mock(ObjectStorageService.class);
    private final StorageLocationServiceImpl service = new StorageLocationServiceImpl(repository,
            mock(StorageLocationMapper.class), mock(AuditService.class), new StorageLocationValidator(false, ""), factory);

    @BeforeEach
    void setUp() {
        TenantContext.set(UUID.randomUUID(), UUID.randomUUID());
        when(factory.resolveUnencrypted(any())).thenReturn(adapter);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void unreachableLocationIsNotPersisted() {
        when(adapter.upload(any(), any(), any(), org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenThrow(new StorageUploadException("k", new RuntimeException("no route")));
        var request = new CreateStorageLocationRequest("x", StorageProvider.S3, null, "us-east-1", "bucket", null, false, null);
        assertThatThrownBy(() -> service.createLocation(request)).isInstanceOf(InvalidStorageLocationException.class);
        verify(repository, never()).save(any());
    }
}
