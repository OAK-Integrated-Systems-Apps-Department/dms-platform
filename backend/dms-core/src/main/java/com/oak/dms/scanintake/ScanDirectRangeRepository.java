package com.oak.dms.scanintake;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface ScanDirectRangeRepository extends JpaRepository<ScanDirectRange, UUID> {

    List<ScanDirectRange> findByTenantIdOrderBySiteLabelAscCidrAsc(UUID tenantId);

    @Modifying(flushAutomatically = true)
    @Query("delete from ScanDirectRange r where r.tenantId = :tenantId")
    void deleteAllForTenant(@Param("tenantId") UUID tenantId);
}
