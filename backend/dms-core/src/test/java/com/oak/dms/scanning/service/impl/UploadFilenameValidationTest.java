package com.oak.dms.scanning.service.impl;

import com.oak.dms.common.exception.InvalidFilenameException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** QA-020: an unusable file name is refused at the door instead of failing in the background and retrying forever. */
class UploadFilenameValidationTest {

    @Test
    void longNameRefused() {
        assertThatThrownBy(() -> IngestionGateImpl.requireUsableFilename("a".repeat(256) + ".pdf"))
                .isInstanceOf(InvalidFilenameException.class);
    }

    @Test
    void controlCharacterRefused() {
        assertThatThrownBy(() -> IngestionGateImpl.requireUsableFilename("bad\u0000name.pdf"))
                .isInstanceOf(InvalidFilenameException.class);
    }

    @Test
    void ordinaryAndMaxLengthNamesAccepted() {
        assertThatCode(() -> IngestionGateImpl.requireUsableFilename("Report 2026 (final).pdf")).doesNotThrowAnyException();
        assertThatCode(() -> IngestionGateImpl.requireUsableFilename("a".repeat(255))).doesNotThrowAnyException();
        assertThatCode(() -> IngestionGateImpl.requireUsableFilename(null)).doesNotThrowAnyException();
    }
}
