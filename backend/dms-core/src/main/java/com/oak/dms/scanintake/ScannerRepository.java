package com.oak.dms.scanintake;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScannerRepository extends JpaRepository<Scanner, UUID> {

    Optional<Scanner> findByScannerIdAndTenantId(UUID scannerId, UUID tenantId);

    Optional<Scanner> findByTenantIdAndDeviceKey(UUID tenantId, String deviceKey);

    List<Scanner> findByGatewayIdOrderByLabelAsc(UUID gatewayId);

    List<Scanner> findByTenantIdOrderByLabelAsc(UUID tenantId);
}
