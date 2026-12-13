package com.oak.dms.scanintake;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IntakeSourceRepository extends JpaRepository<IntakeSource, UUID> {

    Optional<IntakeSource> findBySourceIdAndTenantId(UUID sourceId, UUID tenantId);

    List<IntakeSource> findByGatewayIdOrderByLabelAsc(UUID gatewayId);

    List<IntakeSource> findByTenantIdOrderByLabelAsc(UUID tenantId);
}
