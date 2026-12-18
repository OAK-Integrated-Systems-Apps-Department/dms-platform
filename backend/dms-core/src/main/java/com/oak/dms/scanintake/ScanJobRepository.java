package com.oak.dms.scanintake;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScanJobRepository extends JpaRepository<ScanJob, UUID> {

    Optional<ScanJob> findByJobIdAndTenantId(UUID jobId, UUID tenantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from ScanJob j where j.jobId = :jobId and j.tenantId = :tenantId")
    Optional<ScanJob> lockByJobIdAndTenantId(@Param("jobId") UUID jobId, @Param("tenantId") UUID tenantId);

    boolean existsByScannerId(UUID scannerId);

    boolean existsByGatewayId(UUID gatewayId);

    List<ScanJob> findTop50ByTenantIdAndRequesterIdOrderByCreatedAtDesc(UUID tenantId, UUID requesterId);

    /**
     * The oldest queued job for any of the gateway's enabled scanners, locked and skipping rows another claim holds,
     * so two pollers can never take the same job. A scanner already busy is left out: the partial unique index is the
     * backstop, this keeps the common case from ever hitting it.
     */
    @Query(value = """
            select j.* from scan_jobs j
            join scanners s on s.scanner_id = j.scanner_id
            where j.gateway_id = :gatewayId and j.tenant_id = :tenantId and j.status = 'queued'
              and s.enabled = true
              and not exists (select 1 from scan_jobs a where a.scanner_id = j.scanner_id
                              and a.status in ('claimed','scanning','awaiting','uploading'))
            order by j.created_at
            limit 1 for update of j skip locked
            """, nativeQuery = true)
    Optional<ScanJob> lockNextClaimable(@Param("gatewayId") UUID gatewayId, @Param("tenantId") UUID tenantId);

    /** Uploads whose antivirus verdict was still pending when the PDF arrived. */
    List<ScanJob> findTop100ByStatusAndScanResultIdIsNotNull(String status);

    boolean existsByScannerIdAndStatusIn(UUID scannerId, List<String> statuses);

    /** Lapsed leases - except uploads already ticketed, which ScanIntakeService.reconcilePending settles from the ticket. */
    @Query("select j from ScanJob j where j.status in ('claimed','scanning','awaiting','uploading') and j.leaseExpiresAt < :now "
            + "and j.scanResultId is null")
    List<ScanJob> findExpiredLeases(@Param("now") OffsetDateTime now);

    @Query("select j from ScanJob j where j.status = 'queued' and j.createdAt < :cutoff")
    List<ScanJob> findStaleQueued(@Param("cutoff") OffsetDateTime cutoff);
}
