package com.payflow.compensation;

import com.payflow.audit.AuditService;
import com.payflow.shared.api.Versions;
import com.payflow.shared.error.ApiException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ComponentService {

    public record ComponentRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z][A-Za-z0-9_]{1,19}") String code,
            @NotBlank @Size(min = 2, max = 80) String name,
            @NotNull @Pattern(regexp = "EARNING|DEDUCTION|EMPLOYER_CONTRIBUTION") String kind,
            @NotNull @Pattern(regexp = "FIXED|PERCENT_OF_CTC|PERCENT_OF_COMPONENT|BALANCING") String calculationType,
            Boolean prorated,
            Boolean recurring,
            Boolean taxable,
            @Min(1) @Max(1000) Integer displayOrder,
            @Size(max = 300) String description,
            Long version) {
    }

    public record ComponentView(UUID id, String code, String name, String kind, String calculationType, boolean prorated,
            boolean recurring, boolean taxable, int displayOrder, String description, String status, boolean inActiveStructure,
            long version) {
    }

    private static final String SELECT = """
            select c.*, exists (select 1 from payflow.salary_structure_items i
                                join payflow.salary_structure_versions v on v.company_id = i.company_id and v.id = i.structure_version_id
                                where i.company_id = c.company_id and (i.component_id = c.id or i.base_component_id = c.id)
                                  and v.status = 'ACTIVE') as in_active
            from payflow.salary_components c
            """;

    private final JdbcClient jdbc;
    private final AuditService audit;

    public ComponentService(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<ComponentView> list(UUID companyId, boolean includeArchived) {
        return jdbc.sql(SELECT + " where c.company_id = :c and (:all or c.status = 'ACTIVE') order by c.display_order, c.code")
                .param("c", companyId).param("all", includeArchived).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public ComponentView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where c.company_id = :c and c.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Salary component"));
    }

    @Transactional
    public ComponentView create(UUID companyId, ComponentRequest r) {
        validate(r);
        UUID id = jdbc.sql("""
                insert into payflow.salary_components (company_id, code, name, kind, calculation_type, prorated, recurring, taxable,
                    display_order, description)
                values (:c, :code, :name, :kind, :calc, :prorated, :recurring, :taxable, :order, :desc) returning id
                """).param("c", companyId).param("code", r.code().toUpperCase(Locale.ROOT)).param("name", r.name().trim())
                .param("kind", r.kind()).param("calc", r.calculationType())
                .param("prorated", r.prorated() == null || r.prorated()).param("recurring", r.recurring() == null || r.recurring())
                .param("taxable", r.taxable() == null || r.taxable()).param("order", r.displayOrder() == null ? 100 : r.displayOrder())
                .param("desc", r.description() == null || r.description().isBlank() ? null : r.description().trim())
                .query(UUID.class).single();
        audit.record("SALARY_COMPONENT_CREATED", "SALARY_COMPONENT", id, null, Map.of("code", r.code().toUpperCase(Locale.ROOT)));
        return get(companyId, id);
    }

    @Transactional
    public ComponentView update(UUID companyId, UUID id, ComponentRequest r) {
        validate(r);
        ComponentView before = get(companyId, id);
        if (!before.code().equals(r.code().toUpperCase(Locale.ROOT))) {
            throw ApiException.validation("code", "cannot be changed");
        }
        if (before.inActiveStructure() && (!before.kind().equals(r.kind()) || !before.calculationType().equals(r.calculationType()))) {
            throw ApiException.conflict("COMPONENT_IN_USE", "Kind and calculation type cannot change while an active structure uses this component");
        }
        int rows = jdbc.sql("""
                update payflow.salary_components set name = :name, kind = :kind, calculation_type = :calc, prorated = :prorated,
                    recurring = :recurring, taxable = :taxable, display_order = :order, description = :desc, version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("name", r.name().trim()).param("kind", r.kind()).param("calc", r.calculationType())
                .param("prorated", r.prorated() == null || r.prorated()).param("recurring", r.recurring() == null || r.recurring())
                .param("taxable", r.taxable() == null || r.taxable()).param("order", r.displayOrder() == null ? before.displayOrder() : r.displayOrder())
                .param("desc", r.description() == null || r.description().isBlank() ? null : r.description().trim())
                .param("c", companyId).param("id", id).param("v", Versions.require(r.version())).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The component was changed by someone else; reload and try again");
        }
        ComponentView after = get(companyId, id);
        audit.record("SALARY_COMPONENT_UPDATED", "SALARY_COMPONENT", id, AuditService.change(
                Map.of("name", before.name(), "kind", before.kind(), "calculationType", before.calculationType(), "prorated", before.prorated()),
                Map.of("name", after.name(), "kind", after.kind(), "calculationType", after.calculationType(), "prorated", after.prorated())), null);
        return after;
    }

    @Transactional
    public ComponentView setArchived(UUID companyId, UUID id, boolean archived, long expectedVersion) {
        ComponentView current = get(companyId, id);
        if (current.version() != expectedVersion) {
            throw ApiException.conflict("STALE_UPDATE", "The component changed since you loaded it; reload and try again");
        }
        if (archived && current.inActiveStructure()) {
            throw ApiException.conflict("COMPONENT_IN_USE", "An active salary structure still uses this component");
        }
        int rows = jdbc.sql("update payflow.salary_components set status = :s, version = version + 1 where company_id = :c and id = :id and version = :v")
                .param("s", archived ? "ARCHIVED" : "ACTIVE").param("c", companyId).param("id", id).param("v", expectedVersion).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The component changed since you loaded it; reload and try again");
        }
        audit.record(archived ? "SALARY_COMPONENT_ARCHIVED" : "SALARY_COMPONENT_RESTORED", "SALARY_COMPONENT", id);
        return get(companyId, id);
    }

    private static void validate(ComponentRequest r) {
        if ("BALANCING".equals(r.calculationType()) && !"EARNING".equals(r.kind())) {
            throw ApiException.validation("calculationType", "BALANCING is only allowed for earnings");
        }
    }

    private ComponentView map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new ComponentView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"), rs.getString("kind"),
                rs.getString("calculation_type"), rs.getBoolean("prorated"), rs.getBoolean("recurring"), rs.getBoolean("taxable"),
                rs.getInt("display_order"), rs.getString("description"), rs.getString("status"), rs.getBoolean("in_active"),
                rs.getLong("version"));
    }
}
