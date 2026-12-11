package com.oak.dms.scanintake;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScanCheckRepository extends JpaRepository<ScanCheck, UUID> {

    Optional<ScanCheck> findFirstByScannerIdAndTenantIdOrderByCreatedAtDesc(UUID scannerId, UUID tenantId);

    Optional<ScanCheck> findByCheckIdAndTenantId(UUID checkId, UUID tenantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from ScanCheck c where c.checkId = :id and c.gatewayId = :gatewayId")
    Optional<ScanCheck> lockForGateway(@Param("id") UUID id, @Param("gatewayId") UUID gatewayId);

    /** The oldest pending check for a gateway, locked and skipping rows another claim holds. */
    @Query(value = "select * from scan_checks where gateway_id = :gatewayId and tenant_id = :tenantId and state = 'pending' "
            + "order by created_at limit 1 for update skip locked", nativeQuery = true)
    Optional<ScanCheck> lockNextPending(@Param("gatewayId") UUID gatewayId, @Param("tenantId") UUID tenantId);

    /** Checks nobody finished: the gateway vanished, or crashed mid-check. */
    @Query("select c from ScanCheck c where c.state in ('pending','running') and c.createdAt < :cutoff")
    List<ScanCheck> findStale(@Param("cutoff") OffsetDateTime cutoff);

    boolean existsByScannerIdAndState(UUID scannerId, String state);

    boolean existsByScannerIdAndStateIn(UUID scannerId, java.util.List<String> states);
}
