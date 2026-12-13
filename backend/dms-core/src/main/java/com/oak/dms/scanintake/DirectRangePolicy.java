package com.oak.dms.scanintake;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Who may scan directly from the DMS server, and where. A target must lie inside a range the deployment approved
 * ({@code dms.scanintake.direct-approved-ranges}, set by whoever runs this installation) AND inside a range the platform
 * administrator granted this organisation (per site). With either list empty, direct scanning is simply not available,
 * so a tenant administrator can never point the server at an address of their own choosing.
 */
@Component
public class DirectRangePolicy {

    private final List<Cidr> deployment;
    private final ScanDirectRangeRepository ranges;

    public DirectRangePolicy(@Value("${dms.scanintake.direct-approved-ranges:}") String approved, ScanDirectRangeRepository ranges) {
        this.deployment = parseList(approved);
        this.ranges = ranges;
    }

    /** A parsed IPv4 range. */
    record Cidr(int network, int mask, String text) {
        boolean contains(int ip) {
            return (ip & mask) == network;
        }
    }

    /** {@code a.b.c.d/n}, private space only, no wider than /16: an approval cannot reach into the public internet. */
    static Cidr parse(String raw) {
        String text = raw == null ? "" : raw.strip();
        String[] parts = text.split("/");
        if (parts.length != 2) {
            throw ScanIntakeException.badRequest("RANGE_INVALID", "A range looks like 192.168.1.0/24.");
        }
        int ip = ipToInt(parts[0]);
        int bits;
        try {
            bits = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            throw ScanIntakeException.badRequest("RANGE_INVALID", "A range looks like 192.168.1.0/24.");
        }
        if (bits < 16 || bits > 32) {
            throw ScanIntakeException.badRequest("RANGE_TOO_WIDE", "A range must be /16 or narrower (up to /32).");
        }
        int mask = bits == 0 ? 0 : -1 << (32 - bits);
        int network = ip & mask;
        int a = network >>> 24;
        int b = (network >>> 16) & 255;
        boolean privateSpace = a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168);
        if (!privateSpace) {
            throw ScanIntakeException.badRequest("RANGE_NOT_PRIVATE", "Only office network ranges (10.x, 172.16-31.x, 192.168.x) can be approved.");
        }
        return new Cidr(network, mask, (network >>> 24) + "." + ((network >>> 16) & 255) + "." + ((network >>> 8) & 255) + "." + (network & 255) + "/" + bits);
    }

    static int ipToInt(String ip) {
        String[] p = ip.strip().split("\\.");
        if (p.length != 4) {
            throw ScanIntakeException.badRequest("IP_INVALID", "Enter the scanner's IP address, for example 192.168.1.50.");
        }
        int v = 0;
        for (String s : p) {
            int n;
            try {
                n = Integer.parseInt(s);
            } catch (NumberFormatException e) {
                throw ScanIntakeException.badRequest("IP_INVALID", "Enter the scanner's IP address, for example 192.168.1.50.");
            }
            if (n < 0 || n > 255) {
                throw ScanIntakeException.badRequest("IP_INVALID", "Each part of an IP address is between 0 and 255.");
            }
            v = (v << 8) | n;
        }
        return v;
    }

    private static List<Cidr> parseList(String csv) {
        List<Cidr> out = new ArrayList<>();
        if (csv != null) {
            for (String s : csv.split(",")) {
                if (!s.isBlank()) {
                    out.add(parse(s));
                }
            }
        }
        return out;
    }

    public boolean deploymentApproves() {
        return !deployment.isEmpty();
    }

    /** The ranges this organisation may use directly: its own grants, kept only where the deployment also approves them. */
    public List<ScanDirectRange> effectiveRanges(UUID tenantId) {
        return ranges.findByTenantIdOrderBySiteLabelAscCidrAsc(tenantId).stream()
                .filter(r -> deployment.stream().anyMatch(d -> overlaps(d, parse(r.getCidr())))).toList();
    }

    public boolean isAvailable(UUID tenantId) {
        return !effectiveRanges(tenantId).isEmpty();
    }

    /** True when {@code ip} is inside a deployment-approved range and inside one of this organisation's granted ranges. */
    public boolean allows(UUID tenantId, String ip) {
        int v = ipToInt(ip);
        return deployment.stream().anyMatch(d -> d.contains(v))
                && ranges.findByTenantIdOrderBySiteLabelAscCidrAsc(tenantId).stream().anyMatch(r -> parse(r.getCidr()).contains(v));
    }

    public void require(UUID tenantId, String ip) {
        if (!allows(tenantId, ip)) {
            throw ScanIntakeException.conflict("DIRECT_TARGET_NOT_APPROVED", "The server may not scan directly from " + ip
                    + ". Direct scanning is limited to the network ranges your platform administrator approved for your organisation;"
                    + " use an office gateway for other networks.");
        }
    }

    private static boolean overlaps(Cidr a, Cidr b) {
        return a.contains(b.network()) || b.contains(a.network());
    }
}
