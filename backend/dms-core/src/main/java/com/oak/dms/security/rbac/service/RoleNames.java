package com.oak.dms.security.rbac.service;

import java.util.Locale;

/**
 * The one place a role name is put into its canonical form: upper case,
 * underscores read as spaces, runs of whitespace collapsed, trimmed.
 * assistant_manager, "Assistant   Manager" and ASSISTANT MANAGER are the same role name.
 */
public final class RoleNames {

    private RoleNames() {
    }

    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        return raw.replace('_', ' ').trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    }
}
