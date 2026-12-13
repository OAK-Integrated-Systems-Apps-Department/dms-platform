package com.oak.dms.security.rbac;

import static org.assertj.core.api.Assertions.assertThat;

import com.oak.dms.security.rbac.service.RoleNames;
import org.junit.jupiter.api.Test;

class RoleNamesTest {

    @Test
    void normalizesTheDocumentedExamples() {
        assertThat(RoleNames.normalize("assistant_manager")).isEqualTo("ASSISTANT MANAGER");
        assertThat(RoleNames.normalize("Assistant   Manager")).isEqualTo("ASSISTANT MANAGER");
        assertThat(RoleNames.normalize("senior___manager")).isEqualTo("SENIOR MANAGER");
        assertThat(RoleNames.normalize("document_reviewer")).isEqualTo("DOCUMENT REVIEWER");
    }

    @Test
    void trimsAndCollapsesMixedSeparators() {
        assertThat(RoleNames.normalize("  _ a _ _ b\t c _ ")).isEqualTo("A B C");
    }

    @Test
    void isIdempotentSoDuplicatesCompareEqual() {
        String once = RoleNames.normalize("Doc_Reviewer");
        assertThat(RoleNames.normalize(once)).isEqualTo(once);
        assertThat(RoleNames.normalize("doc reviewer")).isEqualTo(RoleNames.normalize("DOC__REVIEWER"));
    }

    @Test
    void nullStaysNull() {
        assertThat(RoleNames.normalize(null)).isNull();
    }
}
