package com.oak.dms.scanintake;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request and response shapes of the scanner-intake API. */
public final class ScanDtos {

    private ScanDtos() {
    }

    // ---- administration ------------------------------------------------------------------------------------------

    public record RegisterGatewayRequest(@NotBlank @Size(max = 120) String label, @Size(max = 120) String siteLabel) {
    }

    public record PairingRequest(@Size(max = 120) String label) {
    }

    /** The code is shown to the administrator once; it is valid for {@code expiresAt} and one use. */
    public record PairingCreated(String code, OffsetDateTime expiresAt) {
    }

    public record RedeemPairingRequest(@NotBlank @Size(max = 40) String code) {
    }

    /** What a gateway app receives for a valid code: its key (never shown again) and who it is. */
    public record PairingRedeemed(UUID gatewayId, String label, String key) {
    }

    public record GatewayResponse(UUID gatewayId, String label, String siteLabel, boolean enabled, String credentialPrefix,
                                  OffsetDateTime lastHeartbeatAt, boolean online, OffsetDateTime createdAt, boolean builtin,
                                  String gatewayVersion, String gatewayOs) {
    }

    /** The built-in (inside the server) gateway: switched on, process alive, and heard from recently. */
    public record BuiltInGatewayStatus(UUID gatewayId, boolean enabled, boolean running, boolean online) {
    }

    /** {@code key} is the gateway's credential - returned ONCE, on registration or rotation, and never again. */
    public record GatewayRegistered(GatewayResponse gateway, String key) {
    }

    public record SetEnabledRequest(@NotNull Boolean enabled) {
    }

    public record SourceRequest(@NotNull UUID gatewayId, @NotBlank @Size(max = 120) String label,
                                @NotBlank String sourceType, UUID destinationFolderId,
                                UUID documentTypeId, @Size(max = 200) String titleTemplate,
                                Boolean openToFolder, Boolean enabled) {
    }

    public record SourceResponse(UUID sourceId, UUID gatewayId, String label, String sourceType, UUID destinationFolderId,
                                 UUID documentTypeId, String titleTemplate, boolean openToFolder, boolean enabled,
                                 OffsetDateTime createdAt, SourceLastResult lastResult) {
    }

    // ---- scanners ------------------------------------------------------------------------------------------------

    public record ScannerResponse(UUID scannerId, UUID gatewayId, String label, String adapterType,
                                  Map<String, Object> capabilities, boolean enabled, boolean online,
                                  OffsetDateTime lastSeenAt, boolean manual, String address,
                                  String gatewayLabel, String siteLabel, boolean direct, CheckResponse lastCheck) {
    }

    /** A connection check or test scan. {@code connection}+{@code passed} = "connection verified"; {@code test_scan}+{@code passed} = "test scan succeeded". */
    public record CheckResponse(UUID checkId, UUID scannerId, String kind, String state, String errorCode, String message,
                                OffsetDateTime createdAt, OffsetDateTime completedAt) {
    }

    public record CreateCheckRequest(@NotBlank String kind) {
    }

    /** What a gateway is asked to run: enough to find the device, never the user or the tenant. */
    public record ClaimedCheck(UUID checkId, String kind, String deviceKey, String deviceRef, String adapterType) {
    }

    public record CheckResult(@NotBlank String state, @Size(max = 40) String errorCode, @Size(max = 500) String message,
                              Map<String, Object> capabilities) {
        public CheckResult(String state, String errorCode, String message) {
            this(state, errorCode, message, null);
        }
    }

    /**
     * One file an administrator may download. {@code id} is the file name; {@code bundlesJava} is true for every native
     * installer (each carries its own Java runtime). The checksum is of the file as served.
     */
    public record GatewayPackage(String id, String os, String arch, String kind, long sizeBytes, String sha256,
                                 boolean bundlesJava) {
    }

    /** The newest installer this DMS holds for a gateway's system, offered to the gateway so it can update itself. */
    public record GatewayUpdate(String version, String id, String sha256, long size) {
    }

    /** What this DMS can hand out: {@code available} is false (and the list empty) when it has no gateway to give. */
    public record GatewayDownloads(String version, String javaRequired, boolean available, List<GatewayPackage> packages) {
    }

    public record DirectRangeDto(@NotBlank @Size(max = 18) String cidr, @Size(max = 120) String siteLabel) {
    }

    public record DirectRangesRequest(@Valid List<@Valid DirectRangeDto> ranges) {
    }

    /** Whether this organisation may scan directly from the server, and from which ranges. */
    public record DirectInfo(boolean deploymentApproved, boolean available, List<DirectRangeDto> ranges) {
    }

    public record SourceLastResult(String state, OffsetDateTime at, String message) {
    }

    /**
     * A scanner added by hand. {@code gatewayId} may be left out when the organisation has exactly one gateway;
     * {@code adapterType} defaults to eSCL.
     */
    public record ScannerRequest(UUID gatewayId, @NotBlank @Size(max = 120) String label, @Size(max = 10) String adapterType,
                                 @NotBlank @Size(max = 45) String ipAddress) {
    }

    // ---- the scan inbox -------------------------------------------------------------------------------------------

    public record InboxItemResponse(UUID itemId, String sourceLabel, String originalFilename, String suggestedTitle,
                                    long sizeBytes, OffsetDateTime receivedAt, boolean filing) {
    }

    public record InboxCount(long pending) {
    }

    public record FileInboxItemRequest(@NotNull UUID folderId, @NotNull UUID documentTypeId,
                                       @NotBlank @Size(max = 300) String title) {
    }

    /** {@code status} is filed or rejected; {@code message} says why a file was refused or that its virus check is pending. */
    public record InboxFiledResponse(String status, UUID documentId, String message) {
    }

    // ---- interactive jobs ----------------------------------------------------------------------------------------

    public record CreateJobRequest(@NotNull UUID folderId, @NotNull UUID scannerId, @NotNull UUID documentTypeId,
                                   @NotBlank @Size(max = 300) String title, Map<String, Object> settings) {
    }

    public record JobResponse(UUID jobId, UUID scannerId, UUID folderId, String title, String status,
                              boolean cancelRequested, UUID documentId, String errorCode, String errorMessage,
                              OffsetDateTime createdAt, OffsetDateTime updatedAt, OffsetDateTime completedAt,
                              int pageCount) {
    }

    // ---- gateway -------------------------------------------------------------------------------------------------

    public record HeartbeatScanner(@NotBlank @Size(max = 200) String deviceKey, @NotBlank @Size(max = 120) String label,
                                   @NotBlank String adapterType, @NotBlank @Size(max = 500) String deviceRef,
                                   Map<String, Object> capabilities) {
    }

    public record HeartbeatRequest(@Valid List<@Valid HeartbeatScanner> scanners, @Size(max = 40) String version,
                                   @Size(max = 80) String os) {
    }

    /** What the gateway needs to know about its own sources after a heartbeat. */
    public record GatewaySource(UUID sourceId, String label, String sourceType, boolean enabled) {
    }

    public record HeartbeatResponse(UUID gatewayId, List<GatewaySource> sources) {
    }

    public record ClaimedJob(UUID jobId, UUID scannerId, String deviceKey, String deviceRef, String adapterType,
                             Map<String, Object> settings, String leaseToken, OffsetDateTime leaseExpiresAt) {
    }

    /** @param pages pages held so far; sent with "awaiting" in a multi-page job */
    public record JobStatusRequest(@NotBlank String status, String errorCode, @Size(max = 500) String errorMessage,
                                   Integer pages) {

        public JobStatusRequest(String status, String errorCode, String errorMessage) {
            this(status, errorCode, errorMessage, null);
        }
    }

    /** @param command next or finish when the person has answered a multi-page job's wait; otherwise null */
    public record JobStatusResponse(String status, boolean cancelRequested, OffsetDateTime leaseExpiresAt, String command) {
    }

    /** The result of an upload, identical on every replay of the same submission. */
    public record SubmissionResult(UUID submissionId, String state, UUID scanResultId, UUID documentId, String message,
                                   boolean replay) {
    }
}
