package com.oak.dms.security.rbac;

import com.oak.dms.security.rbac.catalog.PermissionEnforcement;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA-019 guard: a code labelled not-enforced must not be checked by any controller/service, and the classification
 * covers exactly the 126 codes the QA inventory found unused.
 */
class PermissionEnforcementCatalogTest {

    @Test
    void classificationMatchesQaInventory() {
        assertThat(PermissionEnforcement.notEnforced()).hasSize(126);
        assertThat(PermissionEnforcement.notEnforced().values().stream()
                .collect(Collectors.groupingBy(s -> s, Collectors.counting())))
                .containsEntry(PermissionEnforcement.Status.DEPRECATED, 11L)
                .containsEntry(PermissionEnforcement.Status.REDUNDANT, 35L)
                .containsEntry(PermissionEnforcement.Status.RESERVED, 80L);
        assertThat(PermissionEnforcement.of("docm.documents.view")).isEqualTo(PermissionEnforcement.Status.ENFORCED);
    }

    @Test
    void noGuardInSourceChecksANotEnforcedCode() throws Exception {
        // Names of PermissionCodes constants whose value is labelled not enforced.
        java.util.Map<String, String> constantByName = new java.util.HashMap<>();
        for (var field : com.oak.dms.security.rbac.catalog.PermissionCodes.class.getFields()) {
            if (field.getType() == String.class) {
                String value = (String) field.get(null);
                if (PermissionEnforcement.notEnforced().containsKey(value)) {
                    constantByName.put(field.getName(), value);
                }
            }
        }
        java.util.regex.Pattern guard = java.util.regex.Pattern.compile("(?:hasPermission|hasAnyPermission)\\(([^;]{0,400})");
        StringBuilder offenders = new StringBuilder();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                java.util.regex.Matcher m = guard.matcher(Files.readString(f));
                while (m.find()) {
                    String args = m.group(1);
                    for (String code : PermissionEnforcement.notEnforced().keySet()) {
                        if (args.contains("\"" + code + "\"")) {
                            offenders.append(f.getFileName()).append(" -> ").append(code).append('\n');
                        }
                    }
                    for (String name : constantByName.keySet()) {
                        if (java.util.regex.Pattern.compile("\\b" + name + "\\b").matcher(args).find()) {
                            offenders.append(f.getFileName()).append(" -> ").append(name).append('\n');
                        }
                    }
                }
            }
        }
        assertThat(offenders.toString()).as("guards on codes labelled not enforced").isEmpty();
    }
}
