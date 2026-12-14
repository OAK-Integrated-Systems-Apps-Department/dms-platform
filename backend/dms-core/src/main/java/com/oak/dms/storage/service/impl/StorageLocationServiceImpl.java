package com.oak.dms.storage.service.impl;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.ResourceNotFoundException;
import com.oak.dms.security.auth.TenantContext;
import com.oak.dms.storage.dto.CreateStorageLocationRequest;
import com.oak.dms.storage.dto.StorageLocationResponse;
import com.oak.dms.storage.entity.StorageLocation;
import com.oak.dms.storage.enums.StoragePurpose;
import com.oak.dms.storage.helper.StorageLocationMapper;
import com.oak.dms.storage.repository.StorageLocationRepository;
import com.oak.dms.storage.exception.InvalidStorageLocationException;
import com.oak.dms.storage.service.ObjectStorageServiceFactory;
import com.oak.dms.storage.service.StorageLocationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class StorageLocationServiceImpl implements StorageLocationService {

    private final StorageLocationRepository storageLocationRepository;
    private final StorageLocationMapper storageLocationMapper;
    private final AuditService auditService;
    private final StorageLocationValidator validator;
    private final ObjectStorageServiceFactory storageFactory;

    @Override
    public StorageLocationResponse createLocation(CreateStorageLocationRequest request) {
        UUID tenantId = TenantContext.getTenantId();
        validator.validate(request); // QA-016: refuse unsafe endpoints, paths and credential references up front

        StorageLocation location = StorageLocation.builder()
                .tenantId(tenantId)
                .name(request.name())
                .provider(request.provider())
                .endpoint(request.endpoint())
                .region(request.region())
                .bucket(request.bucket())
                .basePath(request.basePath())
                .pathStyleAccess(request.pathStyleAccess())
                .credentialRef(request.credentialRef())
                .purpose(StoragePurpose.document)
                .status(StorageLocation.Status.active)
                .createdBy(TenantContext.getUserId())
                .build();

        probe(location);
        StorageLocation saved = storageLocationRepository.save(location);
        log.info("Created storage location {} ({}) for tenant {}", saved.getStorageLocationId(),
                saved.getProvider(), tenantId);

        auditService.event(AuditActionCatalog.STORAGE_LOCATION_CREATED)
                .objectType(AuditObjectTypes.STORAGE_LOCATION)
                .objectId(saved.getStorageLocationId())
                .resourceName(saved.getName())
                .outcome(AuditOutcome.SUCCESS)
                .newValue(Map.of("provider", saved.getProvider(), "name", saved.getName()))
                .log();

        return storageLocationMapper.toResponse(saved);
    }

    /**
     * A location is only stored (and so only ever chosen for uploads) once a probe object can be written, read back and
     * deleted through it. An unusable location used to be accepted as "active" and silently broke every upload of the
     * tenant (QA-016 / QA-015). Nothing is persisted when the probe fails.
     */
    private void probe(StorageLocation location) {
        String key = "_probe/" + UUID.randomUUID();
        byte[] payload = "dms-probe".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var adapter = storageFactory.resolveUnencrypted(location);
        try {
            adapter.upload(location, key, new java.io.ByteArrayInputStream(payload), payload.length, "text/plain");
            if (!adapter.exists(location, key)) {
                throw new IllegalStateException("probe object not readable after write");
            }
        } catch (RuntimeException e) {
            log.warn("Storage location probe failed for tenant {}: {}", location.getTenantId(), e.toString());
            throw new InvalidStorageLocationException("STORAGE_LOCATION_UNREACHABLE",
                    "The location could not be written to and read back, so it was not saved. Check the endpoint, bucket and credentials.");
        } finally {
            try {
                adapter.delete(location, key);
            } catch (RuntimeException ignored) {
                // best effort: the probe object is tiny and namespaced
            }
        }
    }

    @Override
    @Transactional(readOnly = true)
    public StorageLocationResponse getLocation(UUID storageLocationId) {
        return storageLocationMapper.toResponse(findOwnedByCallerTenant(storageLocationId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<StorageLocationResponse> listLocations() {
        return storageLocationRepository.findAllByTenantIdAndPurposeAndDeletedFalse(TenantContext.getTenantId(), StoragePurpose.document)
                .stream()
                .map(storageLocationMapper::toResponse)
                .toList();
    }

    private StorageLocation findOwnedByCallerTenant(UUID storageLocationId) {
        StorageLocation location = storageLocationRepository.findByStorageLocationIdAndDeletedFalse(storageLocationId)
                .orElseThrow(() -> new ResourceNotFoundException("StorageLocation", storageLocationId));
        if (!TenantContext.getTenantId().equals(location.getTenantId())) {
            throw new ResourceNotFoundException("StorageLocation", storageLocationId);
        }
        return location;
    }
}
