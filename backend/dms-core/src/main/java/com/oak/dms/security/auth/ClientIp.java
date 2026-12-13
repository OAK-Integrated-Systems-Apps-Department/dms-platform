package com.oak.dms.security.auth;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The one answer to "which address is this request from?" (QA-012).
 * <p>
 * {@code X-Forwarded-For} is a list each proxy appends to, so its <em>leftmost</em> entry is whatever the client chose to
 * send - taking it let anyone dodge the per-IP login limiter by rotating a forged header. Only the entries added by
 * proxies we operate can be trusted, and those are at the <em>right</em> end. {@code trustedHops} is how many such
 * proxies sit in front of the application: the address used is the entry the outermost trusted proxy appended, i.e.
 * the {@code trustedHops}-th from the right. With 0 hops the header is ignored and the socket peer is used.
 * <p>
 * An edge that overwrites the header with the peer address it saw (the production nginx does) yields a single entry,
 * so {@code trustedHops = 1} is correct there as well as behind an appending proxy.
 */
public final class ClientIp {

    private ClientIp() {
    }

    public static String resolve(HttpServletRequest request, int trustedHops) {
        if (request == null) {
            return "unknown";
        }
        if (trustedHops > 0) {
            String header = request.getHeader("X-Forwarded-For");
            if (header != null && !header.isBlank()) {
                String[] hops = header.split(",");
                int index = hops.length - trustedHops;
                // Fewer entries than trusted proxies: the chain is shorter than configured, so use the leftmost we have
                // rather than guess; it was still appended by the nearest proxy.
                String candidate = hops[Math.max(index, 0)].trim();
                if (!candidate.isEmpty()) {
                    return candidate;
                }
            }
        }
        String remote = request.getRemoteAddr();
        return remote == null ? "unknown" : remote;
    }
}
