package com.oak.dms.checkout;

import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.ResourceNotFoundException;
import com.oak.dms.compliance.RetentionEngine;
import com.oak.dms.document.Document;
import com.oak.dms.document.DocumentRepository;
import com.oak.dms.folder.DocumentAccessService;
import com.oak.dms.folder.FolderAccessLevel;
import com.oak.dms.security.auth.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA-001: placing/lifting a legal hold requires the caller to be able to see the document. */
class LegalHoldServiceAccessTest {

    private final DocumentRepository documents = mock(DocumentRepository.class);
    private final DocumentAccessService access = mock(DocumentAccessService.class);
    private final LegalHoldService service =
            new LegalHoldService(documents, mock(AuditService.class), access, mock(RetentionEngine.class));
    private final UUID tenant = UUID.randomUUID();
    private final UUID documentId = UUID.randomUUID();
    private final Document document = mock(Document.class);

    @BeforeEach
    void setUp() {
        TenantContext.set(tenant, UUID.randomUUID());
        when(documents.findByDocumentIdAndTenantIdAndDeletedFalse(documentId, tenant)).thenReturn(Optional.of(document));
        when(access.require(any(), eq(document), eq(FolderAccessLevel.view)))
                .thenThrow(new ResourceNotFoundException("Document", documentId));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void placeIsRefusedAsNotFoundWhenCallerCannotSeeDocument() {
        assertThatThrownBy(() -> service.place(documentId, "why")).isInstanceOf(ResourceNotFoundException.class);
        verify(documents, never()).placeLegalHold(any(), any(), any(), any(), anyString());
    }

    @Test
    void liftIsRefusedAsNotFoundWhenCallerCannotSeeDocument() {
        assertThatThrownBy(() -> service.lift(documentId, "why")).isInstanceOf(ResourceNotFoundException.class);
        verify(documents, never()).liftLegalHold(any(), any());
    }
}
