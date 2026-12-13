package com.oak.dms.scanintake;

import com.oak.dms.scanintake.ScanDtos.DirectRangeDto;
import com.oak.dms.scanintake.ScanDtos.DirectRangesRequest;
import com.oak.dms.security.auth.TenantContext;
import com.oak.dms.tenant.TenantRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * Platform administrators decide, per organisation and site, which office networks the DMS server may scan directly. An
 * organisation's own administrators cannot change this - it is what stops them aiming the server at addresses of their
 * choosing. (The deployment-wide ceiling is configuration: dms.scanintake.direct-approved-ranges.)
 */
@RestController
@RequestMapping("/api/v1/platform/tenants/{tenantId}/scan-direct-ranges")
@RequiredArgsConstructor
@PreAuthorize("hasRole('PLATFORM_ADMIN')")
@Tag(name = "Scanner direct ranges", description = "Networks approved for direct scanning, per organisation")
public class ScanDirectRangeAdminController {

    private final ScanDirectRangeRepository ranges;
    private final TenantRepository tenants;

    @GetMapping
    public List<DirectRangeDto> list(@PathVariable UUID tenantId) {
        return ranges.findByTenantIdOrderBySiteLabelAscCidrAsc(tenantId).stream()
                .map(r -> new DirectRangeDto(r.getCidr(), r.getSiteLabel())).toList();
    }

    @PutMapping
    @Transactional
    @Operation(summary = "Replace the approved ranges for an organisation (each /16 or narrower, private space only)")
    public List<DirectRangeDto> replace(@PathVariable UUID tenantId, @Valid @RequestBody DirectRangesRequest request) {
        if (!tenants.existsById(tenantId)) {
            throw ScanIntakeException.notFound("Organisation");
        }
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<ScanDirectRange> rows = new java.util.ArrayList<>();
        for (DirectRangeDto d : request.ranges() == null ? List.<DirectRangeDto>of() : request.ranges()) {
            String cidr = DirectRangePolicy.parse(d.cidr()).text();
            if (seen.add(cidr)) {
                rows.add(ScanDirectRange.builder().rangeId(UUID.randomUUID()).tenantId(tenantId).cidr(cidr)
                        .siteLabel(d.siteLabel() == null || d.siteLabel().isBlank() ? null : d.siteLabel().strip())
                        .createdBy(TenantContext.getUserIdOrNull()).createdAt(OffsetDateTime.now()).build());
            }
        }
        ranges.deleteAllForTenant(tenantId);
        ranges.saveAll(rows);
        return rows.stream().map(r -> new DirectRangeDto(r.getCidr(), r.getSiteLabel())).toList();
    }
}
