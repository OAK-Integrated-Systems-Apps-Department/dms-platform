package com.oak.dms.security.auth;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;


import static org.assertj.core.api.Assertions.assertThat;

/** QA-012: a forged leading X-Forwarded-For entry must not select the rate-limit bucket. */
class ClientIpTest {

    private static MockHttpServletRequest request(String xff, String remote) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr(remote);
        if (xff != null) {
            r.addHeader("X-Forwarded-For", xff);
        }
        return r;
    }

    @Test
    void usesEntryAppendedByTrustedProxyNotClientSuppliedOne() {
        assertThat(ClientIp.resolve(request("6.6.6.6, 203.0.113.9", "10.0.0.1"), 1)).isEqualTo("203.0.113.9");
    }

    @Test
    void singleEntryFromOverwritingEdgeIsUsed() {
        assertThat(ClientIp.resolve(request("203.0.113.9", "10.0.0.1"), 1)).isEqualTo("203.0.113.9");
    }

    @Test
    void twoTrustedHopsSkipTheInnerProxy() {
        assertThat(ClientIp.resolve(request("6.6.6.6, 203.0.113.9, 10.1.1.1", "10.0.0.1"), 2)).isEqualTo("203.0.113.9");
    }

    @Test
    void zeroHopsIgnoresTheHeader() {
        assertThat(ClientIp.resolve(request("6.6.6.6", "10.0.0.1"), 0)).isEqualTo("10.0.0.1");
    }

    @Test
    void fallsBackToSocketWithoutHeader() {
        assertThat(ClientIp.resolve(request(null, "10.0.0.1"), 1)).isEqualTo("10.0.0.1");
    }
}
