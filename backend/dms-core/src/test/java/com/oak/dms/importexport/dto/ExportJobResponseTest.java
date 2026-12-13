package com.oak.dms.importexport.dto;

import static org.assertj.core.api.Assertions.assertThat;

import com.oak.dms.importexport.entity.ExportJob;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A mixed export says how many chosen documents were left out, without saying why or which. */
class ExportJobResponseTest {

    private static ExportJob job(String params, int included) {
        return ExportJob.builder().requestParams(params).documentCount(included).build();
    }

    @Test
    void chosenDocumentsThatWereLeftOutAreCounted() {
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        ExportJobResponse r = ExportJobResponse.from(job("{\"documentIds\":[\"" + a + "\",\"" + b + "\"]}", 1));
        assertThat(r.requestedCount()).isEqualTo(2);
        assertThat(r.documentCount()).isEqualTo(1);
        assertThat(r.unavailableCount()).isEqualTo(1);
    }

    @Test
    void duplicatesInTheSelectionAreCountedOnce() {
        String a = UUID.randomUUID().toString();
        ExportJobResponse r = ExportJobResponse.from(job("{\"documentIds\":[\"" + a + "\",\"" + a + "\"]}", 1));
        assertThat(r.requestedCount()).isEqualTo(1);
        assertThat(r.unavailableCount()).isZero();
    }

    @Test
    void everythingIncludedMeansNothingUnavailable() {
        String a = UUID.randomUUID().toString();
        assertThat(ExportJobResponse.from(job("{\"documentIds\":[\"" + a + "\"]}", 1)).unavailableCount()).isZero();
    }

    @Test
    void folderAndDateRangeExportsHaveNoSelectionToCompareWith() {
        ExportJobResponse r = ExportJobResponse.from(job("{\"folderId\":\"" + UUID.randomUUID() + "\"}", 5));
        assertThat(r.requestedCount()).isNull();
        assertThat(r.unavailableCount()).isZero();
        assertThat(ExportJobResponse.from(job("{}", 3)).requestedCount()).isNull();
    }

    @Test
    void theResponseCarriesNoIdsOrReasons() {
        String a = UUID.randomUUID().toString();
        String text = ExportJobResponse.from(job("{\"documentIds\":[\"" + a + "\"]}", 0)).toString();
        assertThat(text).doesNotContain(a);
    }
}
