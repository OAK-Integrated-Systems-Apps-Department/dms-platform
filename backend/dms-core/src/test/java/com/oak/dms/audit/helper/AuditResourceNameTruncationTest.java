package com.oak.dms.audit.helper;

import com.oak.dms.audit.service.AuditService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** QA-020: audit_events.resource_name is varchar(255); a longer name must not break the operation being audited. */
class AuditResourceNameTruncationTest {

    @Test
    void overlongResourceNameIsTruncatedTo255() {
        AuditEventBuilder b = new AuditEventBuilder(mock(AuditService.class), "X");
        b.resourceName("n".repeat(400));
        assertThat(b.resourceName()).hasSize(255);
    }
}
