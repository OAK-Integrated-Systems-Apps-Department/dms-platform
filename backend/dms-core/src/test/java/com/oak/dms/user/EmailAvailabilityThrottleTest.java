package com.oak.dms.user;

import com.oak.dms.common.exception.TooManyAuthAttemptsException;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** QA-009: the cross-tenant e-mail lookup is rate limited per caller. */
class EmailAvailabilityThrottleTest {

    @Test
    void thirtyChecksPassThe31stIsRefusedAndAnotherUserIsUnaffected() {
        EmailAvailabilityThrottle throttle = new EmailAvailabilityThrottle();
        UUID me = UUID.randomUUID();
        for (int i = 0; i < EmailAvailabilityThrottle.MAX_PER_WINDOW; i++) {
            throttle.checkAndRecord(me);
        }
        assertThatThrownBy(() -> throttle.checkAndRecord(me)).isInstanceOf(TooManyAuthAttemptsException.class);
        assertThatCode(() -> throttle.checkAndRecord(UUID.randomUUID())).doesNotThrowAnyException();
    }
}
