package com.oak.dms.folder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.oak.dms.common.exception.ApiException;
import com.oak.dms.common.exception.ResourceNotFoundException;
import com.oak.dms.document.Document;
import com.oak.dms.folder.DocumentAccessService.DocumentAccessView;
import com.oak.dms.security.auth.TenantContext;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Move and Delete both go through {@link DocumentAccessService#requireOwnerOrManager}, per document, on the server
 * - so a client that skips the page's own checks (or a stale page) still cannot touch a document the caller neither
 * owns nor manages. The permission itself is {@code @PreAuthorize} on the endpoint; this is the resource-level half.
 */
class DocumentMoveDeleteGuardTest {

    private static final UUID ME = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();

    private final DocumentAccessService service =
            new DocumentAccessService(null, null, null, null, null, null, null, null, null);
    private final DocumentAccessView view = mock(DocumentAccessView.class);

    @BeforeEach
    void caller() {
        TenantContext.set(UUID.randomUUID(), ME);
    }

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    private Document ownedBy(UUID owner, FolderAccessLevel level) {
        Document d = new Document();
        d.setDocumentId(UUID.randomUUID());
        d.setTitle("Report");
        d.setOwnerUserId(owner);
        when(view.level(d)).thenReturn(level);
        return d;
    }

    @Test
    void ownerWithEditMayMoveOrDeleteTheirOwnDocument() {
        Document d = ownedBy(ME, FolderAccessLevel.edit);
        assertThat(service.requireOwnerOrManager(view, d)).isSameAs(d);
    }

    @Test
    void managerMayActOnSomeoneElsesDocument() {
        Document d = ownedBy(OTHER, FolderAccessLevel.manage);
        assertThat(service.requireOwnerOrManager(view, d)).isSameAs(d);
    }

    @Test
    void editorWhoIsNotTheOwnerIsRefusedWith403() {
        Document d = ownedBy(OTHER, FolderAccessLevel.edit);
        assertThatThrownBy(() -> service.requireOwnerOrManager(view, d))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getStatus().value())
                .isEqualTo(403);
    }

    @Test
    void viewerIsRefusedWith403EvenForTheirOwnDocument() {
        Document d = ownedBy(ME, FolderAccessLevel.view);
        assertThatThrownBy(() -> service.requireOwnerOrManager(view, d))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getStatus().value())
                .isEqualTo(403);
    }

    @Test
    void aDocumentHiddenFromTheCallerIsNotFound() {
        Document d = ownedBy(OTHER, FolderAccessLevel.none);
        assertThatThrownBy(() -> service.requireOwnerOrManager(view, d))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
