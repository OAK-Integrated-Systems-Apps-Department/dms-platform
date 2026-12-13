package com.oak.dms.scanintake;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IntakeSubmissionRepository extends JpaRepository<IntakeSubmission, UUID> {

    /** Locked, so two concurrent retries of one submission take turns instead of both ingesting. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from IntakeSubmission s where s.gatewayId = :gatewayId and s.scopeKey = :scopeKey "
            + "and s.submissionKey = :submissionKey")
    Optional<IntakeSubmission> lockByKey(@Param("gatewayId") UUID gatewayId, @Param("scopeKey") String scopeKey,
                                         @Param("submissionKey") String submissionKey);

    Optional<IntakeSubmission> findFirstByTenantIdAndScopeKeyOrderByUpdatedAtDesc(UUID tenantId, String scopeKey);

    Optional<IntakeSubmission> findByGatewayIdAndScopeKeyAndSubmissionKey(UUID gatewayId, String scopeKey, String submissionKey);

    /** Accepted submissions whose document is still private (cloud scan was pending) and should open to its folder. */
    List<IntakeSubmission> findTop100ByStateAndOpenToFolderTrueAndScanResultIdIsNotNull(String state);
}
