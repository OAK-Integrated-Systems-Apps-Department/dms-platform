package com.oak.dms.gateway;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SelfUpdaterTest {

    @Test
    void comparesVersionsNumerically() {
        assertThat(SelfUpdater.isNewer("0.0.7", "0.0.6")).isTrue();
        assertThat(SelfUpdater.isNewer("0.0.10", "0.0.9")).isTrue();
        assertThat(SelfUpdater.isNewer("1.0.0", "0.9.9")).isTrue();
        assertThat(SelfUpdater.isNewer("0.0.6", "0.0.6")).isFalse();
        assertThat(SelfUpdater.isNewer("0.0.5", "0.0.6")).isFalse();
        assertThat(SelfUpdater.isNewer("0.0.7-rc1", "0.0.6")).isTrue();
    }

    @Test
    void anUnreadableVersionIsNeverNewer() {
        assertThat(SelfUpdater.isNewer(null, "0.0.6")).isFalse();
        assertThat(SelfUpdater.isNewer("latest", "0.0.6")).isFalse();
        assertThat(SelfUpdater.isNewer("0.0.7", null)).isFalse();
    }

    @Test
    void aDownloadMustMatchTheAnnouncedSizeAndChecksum(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("x.msi");
        Files.writeString(f, "installer bytes");
        String sha = SelfUpdater.sha256(f);
        assertThat(SelfUpdater.matches(f, new DmsClient.UpdateOffer("0.0.7", "x.msi", sha, Files.size(f)))).isTrue();
        assertThat(SelfUpdater.matches(f, new DmsClient.UpdateOffer("0.0.7", "x.msi", sha.toUpperCase(), Files.size(f)))).isTrue();
        assertThat(SelfUpdater.matches(f, new DmsClient.UpdateOffer("0.0.7", "x.msi", "0".repeat(64), Files.size(f)))).isFalse();
        assertThat(SelfUpdater.matches(f, new DmsClient.UpdateOffer("0.0.7", "x.msi", sha, Files.size(f) + 1))).isFalse();
    }
}
