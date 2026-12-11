package com.oak.dms.scanintake;

import com.oak.dms.user.User;
import com.oak.dms.workflow.support.WorkflowApiSupport;
import com.oak.dms.workflow.support.WorkflowFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** A damaged or empty release folder never breaks the page: nothing is offered (there is no portable fallback), and nothing can be fetched. */
@SpringBootTest
@Import(WorkflowFixtures.class)
class GatewayDownloadsFallbackIT extends WorkflowApiSupport {

    private static final String BASE = "/api/v1/admin/scanning";

    @DynamicPropertySource
    static void folder(DynamicPropertyRegistry registry) throws Exception {
        Path dir = Files.createTempDirectory("dms-gateway-artifacts-broken");
        Files.writeString(dir.resolve("gateway-manifest.json"), "{ this is not json");
        registry.add("dms.scanintake.gateway-artifacts-dir", dir::toString);
    }

    @Test
    void aBrokenManifestOffersNothing_thereIsNoJarFallback() throws Exception {
        UUID tenant = fx.tenant();
        User admin = fx.user(tenant, "Admin");
        JsonNode list = call(get(BASE + "/gateway-downloads"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(list.get("available").asBoolean()).isFalse();
        assertThat(list.get("packages")).isEmpty();

        MockHttpServletResponse r = mvc.perform(get(BASE + "/gateway-downloads/scan-gateway.jar").with(fx.tenantAdminJwtFor(admin))).andReturn().getResponse();
        assertThat(r.getStatus()).isEqualTo(404);
    }
}
