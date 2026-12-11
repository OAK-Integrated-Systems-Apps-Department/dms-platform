package com.oak.dms.scanintake;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface ScanInboxItemRepository extends JpaRepository<ScanInboxItem, UUID> {

    Optional<ScanInboxItem> findByItemIdAndTenantId(UUID itemId, UUID tenantId);

    Page<ScanInboxItem> findByTenantIdAndStatusInOrderByReceivedAtAsc(UUID tenantId, Collection<String> statuses, Pageable pageable);

    long countByTenantIdAndStatusIn(UUID tenantId, Collection<String> statuses);

    /**
     * Takes an item for filing: only a pending one, or one whose earlier attempt died long enough ago to be given up on.
     * Returns 1 when this caller got it, 0 when someone else did or it is already dealt with.
     */
    @Modifying
    @Query("update ScanInboxItem i set i.status = 'filing', i.claimedAt = :now where i.itemId = :id and i.tenantId = :tenantId "
            + "and (i.status = 'pending' or (i.status = 'filing' and i.claimedAt < :stale))")
    int claim(@Param("id") UUID itemId, @Param("tenantId") UUID tenantId, @Param("now") OffsetDateTime now,
              @Param("stale") OffsetDateTime stale);
}
