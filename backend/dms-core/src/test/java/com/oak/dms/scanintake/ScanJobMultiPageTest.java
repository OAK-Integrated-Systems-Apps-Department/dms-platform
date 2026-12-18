package com.oak.dms.scanintake;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oak.dms.scanintake.ScanDtos.JobResponse;
import com.oak.dms.scanintake.ScanDtos.JobStatusRequest;
import com.oak.dms.scanintake.ScanDtos.JobStatusResponse;
import com.oak.dms.security.auth.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A multi-page scan job: it waits for the person between pages, and hands each answer to the gateway exactly once. */
class ScanJobMultiPageTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final String LEASE = "lease-token";

    private final ScanJobRepository jobs = mock(ScanJobRepository.class);
    private final ScanJobService service = new ScanJobService(jobs, null, null, null, null, null, null, null, null, null,
            new ObjectMapper());
    private final ScanGateway gateway = ScanGateway.builder().gatewayId(UUID.randomUUID()).tenantId(TENANT).build();
    private ScanJob job;

    @BeforeEach
    void setUp() {
        TenantContext.set(TENANT, USER);
        job = ScanJob.builder().jobId(UUID.randomUUID()).tenantId(TENANT).gatewayId(gateway.getGatewayId())
                .requesterId(USER).title("Contract").settings("{}").status(ScanJob.SCANNING)
                .leaseTokenHash(GatewayCredentials.hash(LEASE)).leaseExpiresAt(OffsetDateTime.now().plusMinutes(1))
                .createdAt(OffsetDateTime.now()).updatedAt(OffsetDateTime.now()).build();
        when(jobs.lockByJobIdAndTenantId(job.getJobId(), TENANT)).thenReturn(Optional.of(job));
        when(jobs.save(any(ScanJob.class))).thenAnswer(i -> i.getArgument(0));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private JobStatusResponse report(String status, Integer pages) {
        return service.report(gateway, job.getJobId(), LEASE, new JobStatusRequest(status, null, null, pages));
    }

    @Test
    void aGatewayHoldingAPageMovesTheJobToAwaitingWithItsPageCount() {
        JobStatusResponse reply = report("awaiting", 1);
        assertThat(reply.status()).isEqualTo(ScanJob.AWAITING);
        assertThat(reply.command()).isNull();
        assertThat(job.getPageCount()).isEqualTo(1);
    }

    @Test
    void anAnswerIsHandedOverOnceAndTheJobMovesOn() {
        report("awaiting", 1);
        JobResponse asked = service.requestNextPage(job.getJobId());
        assertThat(asked.status()).isEqualTo(ScanJob.AWAITING); // still waiting until the gateway collects it

        JobStatusResponse collected = report("awaiting", 1);
        assertThat(collected.command()).isEqualTo("next");
        assertThat(collected.status()).isEqualTo(ScanJob.SCANNING);
        assertThat(job.getPendingCommand()).isNull();
    }

    @Test
    void finishIsHandedOverTheSameWay() {
        report("awaiting", 2);
        service.requestFinish(job.getJobId());
        assertThat(report("awaiting", 2).command()).isEqualTo("finish");
    }

    @Test
    void youCannotAnswerAJobThatIsNotWaitingOrAlreadyAnswered() {
        assertThatThrownBy(() -> service.requestNextPage(job.getJobId())).isInstanceOf(ScanIntakeException.class); // scanning
        report("awaiting", 1);
        service.requestFinish(job.getJobId());
        assertThatThrownBy(() -> service.requestNextPage(job.getJobId())).isInstanceOf(ScanIntakeException.class); // answered
    }

    @Test
    void aLateScanningRenewalDoesNotPullAWaitingJobOutOfItsWait() {
        report("awaiting", 1);
        assertThat(report("scanning", null).status()).isEqualTo(ScanJob.AWAITING);
    }

    @Test
    void multiPageNeedsAScannerThatAdvertisesIt() {
        assertThatThrownBy(() -> service.validated(Map.of("multiPage", true), Map.of("duplex", false)))
                .isInstanceOf(ScanIntakeException.class);
        assertThat(service.validated(Map.of("multiPage", true), Map.of("multiPage", true))).containsEntry("multiPage", true);
    }
}
