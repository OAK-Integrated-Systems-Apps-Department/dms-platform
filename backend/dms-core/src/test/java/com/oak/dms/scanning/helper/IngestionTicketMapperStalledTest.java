package com.oak.dms.scanning.helper;

import com.oak.dms.scanning.entity.ScanResult;
import com.oak.dms.scanning.enums.ScanResultStatus;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** QA-015: an upload stuck pending is reported as delayed/retrying, not as "being scanned" forever. */
class IngestionTicketMapperStalledTest {

    private final IngestionTicketMapper mapper = new IngestionTicketMapper();

    private static ScanResult pending(OffsetDateTime createdAt) {
        ScanResult row = new ScanResult();
        row.setScanResultId(UUID.randomUUID());
        row.setStatus(ScanResultStatus.pending);
        row.setAttemptCount(0);
        row.setCreatedAt(createdAt);
        return row;
    }

    @Test
    void freshPendingUploadIsBeingScanned() {
        OffsetDateTime now = OffsetDateTime.now();
        var ticket = mapper.toTicket(pending(now.minusSeconds(30)), UUID.randomUUID(), now);
        assertThat(ticket.message()).isEqualTo("Your file is being scanned for malware.");
        assertThat(ticket.retrying()).isFalse();
    }

    @Test
    void oldPendingUploadIsReportedAsDelayed() {
        OffsetDateTime now = OffsetDateTime.now();
        var ticket = mapper.toTicket(pending(now.minusMinutes(30)), UUID.randomUUID(), now);
        assertThat(ticket.message()).isEqualTo(IngestionTicketMapper.STALLED_MESSAGE);
        assertThat(ticket.retrying()).isTrue();
    }
}
