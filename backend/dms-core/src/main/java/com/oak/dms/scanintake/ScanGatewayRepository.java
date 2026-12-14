package com.oak.dms.scanintake;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScanGatewayRepository extends JpaRepository<ScanGateway, UUID> {

    Optional<ScanGateway> findByCredentialHash(String credentialHash);

    Optional<ScanGateway> findByGatewayIdAndTenantId(UUID gatewayId, UUID tenantId);

    List<ScanGateway> findByTenantIdOrderByLabelAsc(UUID tenantId);

    Optional<ScanGateway> findByTenantIdAndBuiltinTrue(UUID tenantId);

    List<ScanGateway> findByBuiltinTrueAndEnabledTrue();

    boolean existsByTenantIdAndLabelIgnoreCase(UUID tenantId, String label);
}
