package com.oak.dms.storage.service.impl;

import com.oak.dms.storage.dto.CreateStorageLocationRequest;
import com.oak.dms.storage.enums.StorageProvider;
import com.oak.dms.storage.exception.InvalidStorageLocationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Refuses unsafe storage-location configuration before it is stored (QA-016). A tenant administrator can register a
 * location, and the server later connects to its endpoint / writes under its base path using server credentials, so
 * every field is treated as untrusted input:
 * <ul>
 *   <li><b>endpoint</b> - https only (http only if {@code dms.storage.allow-insecure-endpoints}, for local dev), no
 *       credentials in the URL, and every address the host resolves to must be public: loopback, link-local
 *       (169.254.0.0/16 - cloud metadata), private (RFC 1918 / fc00::/7), any-local and multicast are refused. That
 *       closes server-side request forgery through the S3/Azure endpoint override.</li>
 *   <li><b>bucket</b> - required for S3 and Azure, and well formed.</li>
 *   <li><b>basePath</b> (FILE_SYSTEM) - must canonicalise to inside {@code dms.storage.filesystem-root}; with no root
 *       configured, FILE_SYSTEM locations cannot be created through the API at all.</li>
 *   <li><b>credentialRef</b> - a short token ({@code [a-z0-9._-]}, no {@code ..}); it names an out-of-band secret and
 *       must never be usable as a path or lookup key for anything else.</li>
 * </ul>
 * Resolution happens at registration time; the adapters still connect later, so a DNS name that is re-pointed to an
 * internal address afterwards is outside what this can see - run the application's egress through a firewall that
 * blocks those ranges as defence in depth.
 */
@Component
public class StorageLocationValidator {

    static final Pattern CREDENTIAL_REF = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,63}$");
    private static final Pattern BUCKET = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,254}$");
    private static final Pattern REGION = Pattern.compile("^[a-zA-Z0-9-]{1,64}$");

    private final boolean allowInsecureEndpoints;
    private final String filesystemRoot;

    public StorageLocationValidator(
            @Value("${dms.storage.allow-insecure-endpoints:false}") boolean allowInsecureEndpoints,
            @Value("${dms.storage.filesystem-root:}") String filesystemRoot) {
        this.allowInsecureEndpoints = allowInsecureEndpoints;
        this.filesystemRoot = filesystemRoot == null ? "" : filesystemRoot.trim();
    }

    public void validate(CreateStorageLocationRequest request) {
        if (request.name() != null && request.name().length() > 200) {
            throw refuse("STORAGE_LOCATION_NAME_INVALID", "The name is too long (200 characters at most).");
        }
        if (request.credentialRef() != null && !request.credentialRef().isEmpty()
                && (!CREDENTIAL_REF.matcher(request.credentialRef()).matches() || request.credentialRef().contains(".."))) {
            throw refuse("STORAGE_CREDENTIAL_REF_INVALID",
                    "credentialRef must be a short name of lower-case letters, digits, '.', '_' or '-'.");
        }
        if (request.region() != null && !request.region().isEmpty() && !REGION.matcher(request.region()).matches()) {
            throw refuse("STORAGE_REGION_INVALID", "The region is not a valid region name.");
        }
        StorageProvider provider = request.provider();
        if (provider == StorageProvider.FILE_SYSTEM) {
            validateFileSystem(request);
            return;
        }
        if (request.bucket() == null || !BUCKET.matcher(request.bucket()).matches()) {
            throw refuse("STORAGE_BUCKET_REQUIRED", "A valid bucket (or container) name is required.");
        }
        if (request.endpoint() != null && !request.endpoint().isBlank()) {
            validateEndpoint(request.endpoint().trim());
        } else if (provider == StorageProvider.AZURE_BLOB) {
            throw refuse("STORAGE_ENDPOINT_REQUIRED", "An endpoint is required for Azure Blob storage.");
        }
        validateRelativePath(request.basePath());
    }

    private void validateFileSystem(CreateStorageLocationRequest request) {
        if (filesystemRoot.isEmpty()) {
            throw refuse("STORAGE_FILESYSTEM_DISABLED",
                    "File-system locations are not enabled on this installation (dms.storage.filesystem-root is not set).");
        }
        if (request.basePath() == null || request.basePath().isBlank() || request.basePath().indexOf('\0') >= 0) {
            throw refuse("STORAGE_BASE_PATH_INVALID", "A base path is required.");
        }
        Path root = Path.of(filesystemRoot).toAbsolutePath().normalize();
        Path candidate = root.resolve(request.basePath()).normalize();
        if (!candidate.startsWith(root)) {
            throw refuse("STORAGE_BASE_PATH_OUTSIDE_ROOT", "The base path must be inside the permitted storage root.");
        }
        try {
            // Symlinks are resolved too, where the path already exists.
            Path real = candidate.toFile().exists() ? candidate.toRealPath() : candidate;
            if (!real.startsWith(root.toFile().exists() ? root.toRealPath() : root)) {
                throw refuse("STORAGE_BASE_PATH_OUTSIDE_ROOT", "The base path must be inside the permitted storage root.");
            }
        } catch (IOException e) {
            throw refuse("STORAGE_BASE_PATH_INVALID", "The base path cannot be used.");
        }
    }

    private static void validateRelativePath(String basePath) {
        if (basePath == null || basePath.isEmpty()) {
            return;
        }
        for (String part : basePath.split("[/\\\\]")) {
            if (part.equals("..")) {
                throw refuse("STORAGE_BASE_PATH_INVALID", "The base path must not contain '..'.");
            }
        }
        if (basePath.indexOf('\0') >= 0) {
            throw refuse("STORAGE_BASE_PATH_INVALID", "The base path contains an invalid character.");
        }
    }

    void validateEndpoint(String endpoint) {
        URI uri;
        try {
            uri = new URI(endpoint);
        } catch (URISyntaxException e) {
            throw refuse("STORAGE_ENDPOINT_INVALID", "The endpoint is not a valid URL.");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean schemeOk = scheme.equals("https") || (allowInsecureEndpoints && scheme.equals("http"));
        if (!schemeOk || uri.getHost() == null || uri.getUserInfo() != null) {
            throw refuse("STORAGE_ENDPOINT_INVALID",
                    "The endpoint must be an https URL with a host and no embedded credentials.");
        }
        if (allowInsecureEndpoints) {
            return; // local development: the stack's own storage is on a private address
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(uri.getHost());
        } catch (UnknownHostException e) {
            throw refuse("STORAGE_ENDPOINT_UNRESOLVABLE", "The endpoint host cannot be resolved.");
        }
        for (InetAddress a : addresses) {
            if (isInternal(a)) {
                throw refuse("STORAGE_ENDPOINT_NOT_PUBLIC",
                        "The endpoint resolves to an internal address, which is not allowed.");
            }
        }
    }

    static boolean isInternal(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (b.length == 16) { // unique local fc00::/7
            return (b[0] & 0xFE) == 0xFC;
        }
        // carrier-grade NAT 100.64.0.0/10 and the 0.0.0.0/8 "this network" block
        return (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64 || b[0] == 0;
    }

    private static InvalidStorageLocationException refuse(String code, String message) {
        return new InvalidStorageLocationException(code, message);
    }
}
