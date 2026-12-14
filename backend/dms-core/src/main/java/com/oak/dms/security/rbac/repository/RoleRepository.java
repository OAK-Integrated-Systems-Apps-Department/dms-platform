package com.oak.dms.security.rbac.repository;

import com.oak.dms.security.rbac.entity.Role;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Data access for {@link Role}, scoped to a single tenant on every query -
 * roles are never looked up by id alone, always id + tenantId.
 */
public interface RoleRepository extends JpaRepository<Role, UUID> {

    Optional<Role> findByRoleIdAndTenantIdAndDeletedFalse(UUID roleId, UUID tenantId);

    boolean existsByTenantIdAndRoleNameAndDeletedFalse(UUID tenantId, String roleName);

    /**
     * Realm-wide (cross-tenant) name check. Needed because the DMS role
     * name is mirrored verbatim into Keycloak as the realm role name (see
     * {@link com.oak.dms.security.keycloak.KeycloakUserService}), and
     * Keycloak realm roles are unique per realm, not per tenant, even
     * though every tenant shares one realm. {@code roleName} is only
     * unique per-tenant in this table ({@code uq_roles_tenant_name}), so
     * this must be checked separately before creating/renaming a role.
     */
    boolean existsByRoleNameAndDeletedFalse(String roleName);

    /** Same name once legacy spellings (underscores, case) are read the canonical way. */
    @Query("select count(r) > 0 from Role r where r.tenantId = :tenantId and r.deleted = false "
            + "and upper(replace(r.roleName, '_', ' ')) = :name")
    boolean existsByNormalizedNameInTenant(@Param("tenantId") UUID tenantId, @Param("name") String name);

    @Query("select count(r) > 0 from Role r where r.tenantId = :tenantId and r.deleted = false "
            + "and r.roleId <> :excludeId and upper(replace(r.roleName, '_', ' ')) = :name")
    boolean existsByNormalizedNameInTenantExcluding(@Param("tenantId") UUID tenantId,
                                                    @Param("name") String name,
                                                    @Param("excludeId") UUID excludeId);

    @Query("select r from Role r where r.tenantId = :tenantId and r.deleted = false")
    Page<Role> findAllActiveByTenant(@Param("tenantId") UUID tenantId, Pageable pageable);

    /** Live roles of the tenant whose name contains {@code q} - the folder access picker. */
    @Query("select r from Role r where r.tenantId = :tenantId and r.deleted = false "
            + "and lower(r.roleName) like lower(concat('%', :q, '%')) order by r.roleName")
    List<Role> searchByName(@Param("tenantId") UUID tenantId, @Param("q") String q, Pageable limit);

    List<Role> findAllByRoleIdInAndTenantIdAndDeletedFalse(Collection<UUID> roleIds, UUID tenantId);
}
