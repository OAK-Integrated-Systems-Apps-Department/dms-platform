package com.oak.dms.monitoring;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA-002: monitoring data (metrics, logs, alerts) spans every tenant, so each endpoint must demand the platform
 * administrator role - not a shad.* permission, which a tenant admin holds implicitly.
 */
class MonitoringAuthorizationTest {

    @Test
    void everyEndpointIsPlatformAdminOnly() {
        int endpoints = 0;
        for (Method m : MonitoringController.class.getDeclaredMethods()) {
            if (m.getAnnotation(GetMapping.class) == null) {
                continue;
            }
            endpoints++;
            PreAuthorize guard = m.getAnnotation(PreAuthorize.class);
            assertThat(guard).as("%s must be guarded", m.getName()).isNotNull();
            assertThat(guard.value()).as(m.getName()).isEqualTo("hasRole('PLATFORM_ADMIN')");
        }
        assertThat(endpoints).isGreaterThanOrEqualTo(7);
    }
}
