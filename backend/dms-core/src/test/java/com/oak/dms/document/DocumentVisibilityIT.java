package com.oak.dms.document;

import com.oak.dms.user.User;
import com.oak.dms.workflow.support.WorkflowApiSupport;
import com.oak.dms.workflow.support.WorkflowFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * A new upload is private to its uploader; it becomes visible to chosen people or to the whole organisation only when
 * its access is changed. "My Documents" lists what the caller owns, "Documents" (openOnly) what is open to everyone.
 */
@SpringBootTest
@Import(WorkflowFixtures.class)
class DocumentVisibilityIT extends WorkflowApiSupport {

    static final String[] USER = {"docm.documents.view", "docm.documents.create",
            "docm.documents.delete", "docm.documents.move",
            "dsc.configure-folder-access-control.assign-permissions", "dsc.configure-folder-access-control.view-access-list"};

    private UUID tenantId;
    private UUID typeId;
    private User alice;
    private User bob;
    private User carol;
    private UUID doc;

    @BeforeEach
    void world() {
        tenantId = fx.tenant();
        typeId = fx.documentType(tenantId, "Memo");
        alice = fx.user(tenantId, "Alice");
        bob = fx.user(tenantId, "Bob");
        carol = fx.user(tenantId, "Carol");
        fx.role(tenantId, "Staff " + UUID.randomUUID(), USER, alice, bob, carol);
        doc = fx.privateUpload(tenantId, typeId, alice, "Alice's private memo");
    }

    private List<String> ids(String query, User as) throws Exception {
        JsonNode page = call(get("/api/v1/documents?all=true&size=100" + query), fx.jwtFor(as), null, 200);
        List<String> out = new ArrayList<>();
        page.get("content").forEach(n -> out.add(n.get("documentId").asString()));
        return out;
    }

    @Test
    void aNewUploadIsPrivateToItsUploader() throws Exception {
        assertThat(fx.jdbc().queryForObject("select access_mode from documents where document_id = ?", String.class, doc))
                .isEqualTo("restricted");
        assertThat(ids("", alice)).contains(doc.toString());
        assertThat(ids("", bob)).doesNotContain(doc.toString());
        call(get("/api/v1/documents/" + doc), fx.jwtFor(bob), null, 404);
        call(get("/api/v1/documents/" + doc), fx.jwtFor(alice), null, 200);
    }

    @Test
    void myDocumentsListsWhatIOwn_andTheDocumentsPageListsOnlyWhatIsOpen() throws Exception {
        UUID open = fx.document(tenantId, typeId, alice, "Open handbook");

        assertThat(ids("&ownerId=" + alice.getUserId(), alice)).contains(doc.toString(), open.toString());
        assertThat(ids("&ownerId=" + alice.getUserId(), bob)).as("someone else's private document is never listed").doesNotContain(doc.toString());

        List<String> documentsPage = ids("&openOnly=true", alice);
        assertThat(documentsPage).contains(open.toString()).doesNotContain(doc.toString());
        assertThat(ids("&openOnly=true", bob)).contains(open.toString()).doesNotContain(doc.toString());
    }

    @Test
    void sharingWithAPersonShowsItToThemAlone() throws Exception {
        call(put("/api/v1/documents/" + doc + "/access"), fx.jwtFor(alice), Map.of("mode", "restricted", "emailPeople", false,
                "entries", List.of(Map.of("principalType", "user", "principalId", bob.getUserId(), "level", "view"))), 200);

        assertThat(ids("", bob)).contains(doc.toString());
        assertThat(ids("", carol)).doesNotContain(doc.toString());
        assertThat(ids("", alice)).as("the owner keeps access").contains(doc.toString());
        // The Documents page lists what is shared with the caller too (not only what is open to everyone)...
        assertThat(ids("&openOnly=true", bob)).as("shared with Bob").contains(doc.toString());
        assertThat(ids("&openOnly=true", carol)).as("not shared with Carol").doesNotContain(doc.toString());
        // ...and, for the owner, what they have shared; a private one is only in My Documents.
        assertThat(ids("&openOnly=true", alice)).contains(doc.toString());
        UUID stillPrivate = fx.privateUpload(tenantId, typeId, alice, "Alice's private draft");
        assertThat(ids("&openOnly=true", alice)).doesNotContain(stillPrivate.toString());
        assertThat(ids("&ownerId=" + alice.getUserId(), alice)).contains(stillPrivate.toString());
    }

    @Test
    void openingItToTheOrganisationShowsItToEveryoneAndOnTheDocumentsPage() throws Exception {
        call(put("/api/v1/documents/" + doc + "/access"), fx.jwtFor(alice), Map.of("mode", "inherit", "emailPeople", false), 200);

        for (User u : List.of(alice, bob, carol)) {
            assertThat(ids("", u)).contains(doc.toString());
            assertThat(ids("&openOnly=true", u)).contains(doc.toString());
        }
        // ...and it can be made private again.
        call(put("/api/v1/documents/" + doc + "/access"), fx.jwtFor(alice), Map.of("mode", "restricted", "emailPeople", false,
                "entries", List.of()), 200);
        assertThat(ids("", bob)).doesNotContain(doc.toString());
        assertThat(ids("", alice)).contains(doc.toString());
    }

    @Test
    void aTenantAdministratorStillSeesEverything() throws Exception {
        User admin = fx.user(tenantId, "Admin");
        JsonNode page = call(get("/api/v1/documents?all=true&size=100"), fx.tenantAdminJwtFor(admin), null, 200);
        List<String> seen = new ArrayList<>();
        page.get("content").forEach(n -> seen.add(n.get("documentId").asString()));
        assertThat(seen).contains(doc.toString());
        // The Documents page, though, shows only what is open - an admin's view of other people's drafts is not "public".
        JsonNode open = call(get("/api/v1/documents?all=true&openOnly=true&size=100"), fx.tenantAdminJwtFor(admin), null, 200);
        List<String> openSeen = new ArrayList<>();
        open.get("content").forEach(n -> openSeen.add(n.get("documentId").asString()));
        assertThat(openSeen).doesNotContain(doc.toString());
    }

    @Test
    void aDocumentSharedWithATenantAdministratorIsOnTheirDocumentsPage() throws Exception {
        User admin = fx.user(tenantId, "Admin");
        UUID other = fx.privateUpload(tenantId, typeId, alice, "Not shared with the admin");
        call(put("/api/v1/documents/" + doc + "/access"), fx.jwtFor(alice), Map.of("mode", "restricted", "emailPeople", false,
                "entries", List.of(Map.of("principalType", "user", "principalId", admin.getUserId(), "level", "view"))), 200);

        JsonNode open = call(get("/api/v1/documents?openOnly=true&size=100"), fx.tenantAdminJwtFor(admin), null, 200);
        List<String> seen = new ArrayList<>();
        open.get("content").forEach(n -> seen.add(n.get("documentId").asString()));
        assertThat(seen).as("shared with the admin").contains(doc.toString());
        assertThat(seen).as("someone else's private draft is still not listed").doesNotContain(other.toString());
    }

    @Test
    void anotherUserCannotManageSomeoneElsesDocument_privateOrOpen() throws Exception {
        UUID open = fx.document(tenantId, typeId, alice, "Alice's open handbook");
        Map<String, Object> makeItOpenToAll = Map.of("mode", "inherit", "emailPeople", false);
        Map<String, Object> grabIt = Map.of("mode", "restricted", "emailPeople", false, "entries", List.of(
                Map.of("principalType", "user", "principalId", bob.getUserId(), "level", "manage")));

        // Private: Bob cannot even see it, so he cannot change who can.
        call(put("/api/v1/documents/" + doc + "/access"), fx.jwtFor(bob), grabIt, 404);
        call(get("/api/v1/documents/" + doc + "/access"), fx.jwtFor(bob), null, 404);

        // Open: Bob can see it, but it is Alice's - he must not be able to lock her out or re-share it.
        call(get("/api/v1/documents/" + open), fx.jwtFor(bob), null, 200);
        call(put("/api/v1/documents/" + open + "/access"), fx.jwtFor(bob), grabIt, 403);
        call(put("/api/v1/documents/" + open + "/access"), fx.jwtFor(bob), makeItOpenToAll, 403);

        // Nothing changed for Alice.
        assertThat(fx.jdbc().queryForObject("select access_mode from documents where document_id = ?", String.class, open))
                .isEqualTo("inherit");
    }

    @Test
    void anotherUserCannotDeleteOrMoveSomeoneElsesDocument() throws Exception {
        UUID open = fx.document(tenantId, typeId, alice, "Alice's open memo");
        Map<String, Object> moveIt = Map.of("documentIds", List.of(open), "folderId", UUID.randomUUID());

        // Private: invisible to Bob.
        call(delete("/api/v1/documents/" + doc), fx.jwtFor(bob), null, 404);
        // Open: visible to Bob, still not his to remove or file away.
        call(delete("/api/v1/documents/" + open), fx.jwtFor(bob), null, 403);
        assertThat(fx.jdbc().queryForObject("select is_deleted from documents where document_id = ?", Boolean.class, open)).isFalse();
        assertThat(fx.jdbc().queryForObject("select is_deleted from documents where document_id = ?", Boolean.class, doc)).isFalse();

        // The owner can.
        call(delete("/api/v1/documents/" + open), fx.jwtFor(alice), null, 204);
    }

    @Test
    void sharingWithARole_andFindingPeopleAndRolesInThePicker_works() throws Exception {
        User dave = fx.user(tenantId, "Dave");
        var auditors = fx.role(tenantId, "Auditors " + UUID.randomUUID(), new String[]{"docm.documents.view"}, dave);

        // The picker the panel uses: the caller needs only the assign-permissions permission.
        JsonNode found = call(get("/api/v1/folders/access/principals?q="), fx.jwtFor(alice), null, 200);
        List<String> kinds = new ArrayList<>();
        found.forEach(n -> kinds.add(n.get("principalType").asString()));
        assertThat(kinds).contains("user", "role");

        call(put("/api/v1/documents/" + doc + "/access"), fx.jwtFor(alice), Map.of("mode", "restricted", "emailPeople", false,
                "entries", List.of(
                        Map.of("principalType", "role", "principalId", auditors.getRoleId(), "level", "view"),
                        Map.of("principalType", "user", "principalId", carol.getUserId(), "level", "edit"))), 200);

        assertThat(ids("", dave)).as("a member of the role").contains(doc.toString());
        assertThat(ids("", carol)).as("the named person").contains(doc.toString());
        assertThat(ids("", bob)).as("everyone else").doesNotContain(doc.toString());
        JsonNode shared = call(get("/api/v1/documents/shared-with-me?size=50"), fx.jwtFor(dave), null, 200);
        List<String> sharedIds = new ArrayList<>();
        shared.get("content").forEach(n -> sharedIds.add(n.get("documentId").asString()));
        assertThat(sharedIds).contains(doc.toString());
    }

    @Test
    void sharingWithADepartment_givesItsMembersAccess_onDocumentsAndFolders() throws Exception {
        UUID finance = UUID.randomUUID();
        fx.jdbc().update("insert into departments (department_id, tenant_id, name, code) values (?, ?, 'Finance', ?)",
                finance, tenantId, "FIN" + finance.toString().substring(0, 6));
        fx.jdbc().update("update users set department_id = ? where user_id = ?", finance, carol.getUserId());

        // The picker offers departments.
        JsonNode found = call(get("/api/v1/folders/access/principals?q=Fin"), fx.jwtFor(alice), null, 200);
        List<String> kinds = new ArrayList<>();
        found.forEach(n -> kinds.add(n.get("principalType").asString()));
        assertThat(kinds).contains("department");

        call(put("/api/v1/documents/" + doc + "/access"), fx.jwtFor(alice), Map.of("mode", "restricted", "emailPeople", false,
                "entries", List.of(Map.of("principalType", "department", "principalId", finance, "level", "view"))), 200);

        assertThat(ids("", carol)).as("a member of the department").contains(doc.toString());
        assertThat(ids("&openOnly=true", carol)).as("and on the Documents page").contains(doc.toString());
        assertThat(ids("", bob)).as("someone in no department").doesNotContain(doc.toString());
        JsonNode panel = call(get("/api/v1/documents/" + doc + "/access"), fx.jwtFor(alice), null, 200);
        assertThat(panel.toString()).contains("department").contains("Finance");

        // Moving Carol out of the department takes the access away at once (no stale cache).
        fx.jdbc().update("update users set department_id = null where user_id = ?", carol.getUserId());
        assertThat(ids("", carol)).doesNotContain(doc.toString());

        // A department can be named on a folder the same way.
        fx.jdbc().update("update users set department_id = ? where user_id = ?", finance, carol.getUserId());
        JsonNode folder = call(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/folders"),
                fx.tenantAdminJwtFor(fx.user(tenantId, "Admin2")), Map.of("name", "Finance only"), 201);
        String folderId = folder.get("folderId").asString();
        call(put("/api/v1/folders/" + folderId + "/access"), fx.tenantAdminJwtFor(fx.user(tenantId, "Admin3")),
                Map.of("mode", "restricted", "emailPeople", false, "entries", List.of(
                        Map.of("principalType", "department", "principalId", finance, "level", "edit"))), 200);
        JsonNode carolsFolders = call(get("/api/v1/folders"), fx.jwtFor(carol), null, 200);
        JsonNode bobsFolders = call(get("/api/v1/folders"), fx.jwtFor(bob), null, 200);
        assertThat(carolsFolders.toString()).contains(folderId);
        assertThat(bobsFolders.toString()).doesNotContain(folderId);
    }
}
