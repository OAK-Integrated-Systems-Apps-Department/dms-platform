package com.oak.dms.scanintake;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

public interface ScanGatewayPairingRepository extends JpaRepository<ScanGatewayPairing, UUID> {

    Optional<ScanGatewayPairing> findByCodeHash(String codeHash);

    /** Marks the code used, once: 0 rows means it was already used, has expired, or never existed. */
    @Modifying(flushAutomatically = true)
    @Query("update ScanGatewayPairing p set p.usedAt = :now, p.gatewayId = :gatewayId "
            + "where p.pairingId = :id and p.usedAt is null and p.expiresAt > :now")
    int claim(@Param("id") UUID id, @Param("gatewayId") UUID gatewayId, @Param("now") OffsetDateTime now);

    @Modifying
    @Query("delete from ScanGatewayPairing p where p.expiresAt < :cutoff")
    int deleteExpiredBefore(@Param("cutoff") OffsetDateTime cutoff);
}
