package com.oak.dms.document;

import java.util.UUID;

/**
 * Optional narrowing of the document browser: "owned by" a user and/or a department (DOT-NFR-004), and
 * {@code openOnly} - only documents open to everyone who can reach their folder, leaving out the ones with their
 * own access list (every new upload starts that way, so it is visible to its owner alone until shared).
 * All null/false = no filter.
 */
public record OwnerFilter(UUID ownerId, UUID ownerDepartmentId, boolean openOnly) {

    public static final OwnerFilter NONE = new OwnerFilter(null, null, false);

    public OwnerFilter(UUID ownerId, UUID ownerDepartmentId) {
        this(ownerId, ownerDepartmentId, false);
    }
}
