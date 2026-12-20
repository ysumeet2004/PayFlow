package com.payflow.compensation;

import com.payflow.audit.AuditService;
import com.payflow.compensation.SalaryCalculator.Breakdown;
import com.payflow.compensation.SalaryCalculator.CalcType;
import com.payflow.compensation.SalaryCalculator.Item;
import com.payflow.compensation.SalaryCalculator.Kind;
import com.payflow.shared.api.Versions;
import com.payflow.shared.error.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class StructureService {

    public record StructureRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z][A-Za-z0-9_-]{1,29}") String code,
            @NotBlank @Size(min = 2, max = 80) String name,
            @Size(max = 300) String description,
            @NotNull LocalDate effectiveFrom) {
    }

    public record DraftRequest(@NotNull LocalDate effectiveFrom, @Size(max = 300) String notes) {
    }

    public record ItemRequest(
            @NotNull UUID componentId,
            @NotNull @Pattern(regexp = "FIXED|PERCENT_OF_CTC|PERCENT_OF_COMPONENT|BALANCING") String calculationType,
            @DecimalMin("0") @DecimalMax("100000000") BigDecimal value,
            UUID baseComponentId,
            @Min(1) @Max(1000) Integer sortOrder) {
    }

    public record ItemsRequest(@NotEmpty @Size(max = 40) List<@Valid ItemRequest> items, @NotNull Long version) {
    }

    public record PreviewRequest(@NotNull @DecimalMin("1") @DecimalMax("999999999999") BigDecimal annualCtc,
            Map<String, BigDecimal> overrides) {
    }

    public record ItemView(UUID componentId, String componentCode, String componentName, String kind, String calculationType,
            BigDecimal value, UUID baseComponentId, String baseComponentCode, int sortOrder) {
    }

    public record VersionView(UUID id, int versionNo, LocalDate effectiveFrom, String status, String notes, OffsetDateTime activatedAt,
            long assignmentCount, List<ItemView> items, long version) {
    }

    public record StructureView(UUID id, String code, String name, String description, boolean isDefault, String status,
            long version, List<VersionView> versions) {
    }

    private final JdbcClient jdbc;
    private final AuditService audit;

    public StructureService(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<StructureView> list(UUID companyId) {
        List<UUID> ids = jdbc.sql("select id from payflow.salary_structures where company_id = :c order by is_default desc, lower(name)")
                .param("c", companyId).query(UUID.class).list();
        return ids.stream().map(id -> get(companyId, id)).toList();
    }

    @Transactional(readOnly = true)
    public StructureView get(UUID companyId, UUID id) {
        record Head(UUID id, String code, String name, String description, boolean isDefault, String status, long version) {
        }
        Head head = jdbc.sql("select id, code, name, description, is_default, status, version from payflow.salary_structures where company_id = :c and id = :id")
                .param("c", companyId).param("id", id)
                .query((rs, n) -> new Head(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5), rs.getString(6), rs.getLong(7)))
                .optional().orElseThrow(() -> ApiException.notFound("Salary structure"));
        List<VersionView> versions = jdbc.sql("""
                select v.id, v.version_no, v.effective_from, v.status, v.notes, v.activated_at, v.version,
                       (select count(*) from payflow.salary_assignments a where a.company_id = v.company_id
                            and a.structure_version_id = v.id) as assignments
                from payflow.salary_structure_versions v where v.company_id = :c and v.structure_id = :s order by v.version_no desc
                """).param("c", companyId).param("s", id)
                .query((rs, n) -> new VersionView(rs.getObject("id", UUID.class), rs.getInt("version_no"),
                        rs.getObject("effective_from", LocalDate.class), rs.getString("status"), rs.getString("notes"),
                        rs.getObject("activated_at", OffsetDateTime.class), rs.getLong("assignments"),
                        items(companyId, rs.getObject("id", UUID.class)), rs.getLong("version")))
                .list();
        return new StructureView(head.id(), head.code(), head.name(), head.description(), head.isDefault(), head.status(), head.version(), versions);
    }

    @Transactional
    public StructureView create(UUID companyId, UUID actor, StructureRequest r) {
        firstOfMonth(r.effectiveFrom());
        UUID id = jdbc.sql("""
                insert into payflow.salary_structures (company_id, code, name, description, is_default)
                values (:c, :code, :name, :desc, not exists (select 1 from payflow.salary_structures where company_id = :c and is_default))
                returning id
                """).param("c", companyId).param("code", r.code().toUpperCase(Locale.ROOT)).param("name", r.name().trim())
                .param("desc", r.description() == null || r.description().isBlank() ? null : r.description().trim())
                .query(UUID.class).single();
        insertDraft(companyId, id, 1, r.effectiveFrom(), null, actor);
        audit.record("SALARY_STRUCTURE_CREATED", "SALARY_STRUCTURE", id, null, Map.of("code", r.code().toUpperCase(Locale.ROOT)));
        return get(companyId, id);
    }

    @Transactional
    public StructureView createDraft(UUID companyId, UUID structureId, UUID actor, DraftRequest r) {
        get(companyId, structureId);
        firstOfMonth(r.effectiveFrom());
        int next = jdbc.sql("select coalesce(max(version_no), 0) + 1 from payflow.salary_structure_versions where company_id = :c and structure_id = :s")
                .param("c", companyId).param("s", structureId).query(Integer.class).single();
        UUID draft = insertDraft(companyId, structureId, next, r.effectiveFrom(), r.notes(), actor);
        jdbc.sql("""
                insert into payflow.salary_structure_items (company_id, structure_version_id, component_id, calculation_type, value,
                    base_component_id, sort_order)
                select i.company_id, :draft, i.component_id, i.calculation_type, i.value, i.base_component_id, i.sort_order
                from payflow.salary_structure_items i
                where i.company_id = :c and i.structure_version_id = (
                    select v.id from payflow.salary_structure_versions v where v.company_id = :c and v.structure_id = :s
                      and v.status <> 'DRAFT' order by v.version_no desc limit 1)
                """).param("draft", draft).param("c", companyId).param("s", structureId).update();
        audit.record("SALARY_STRUCTURE_DRAFT_CREATED", "SALARY_STRUCTURE", structureId, null, Map.of("versionNo", next));
        return get(companyId, structureId);
    }

    @Transactional
    public StructureView replaceItems(UUID companyId, UUID versionId, ItemsRequest r) {
        UUID structureId = draftStructure(companyId, versionId, Versions.require(r.version()));
        Map<UUID, Map<String, Object>> components = components(companyId);
        for (ItemRequest item : r.items()) {
            Map<String, Object> component = components.get(item.componentId());
            if (component == null || !"ACTIVE".equals(component.get("status"))) {
                throw ApiException.validation("items", "component " + item.componentId() + " does not exist or is archived");
            }
            if (item.baseComponentId() != null && !components.containsKey(item.baseComponentId())) {
                throw ApiException.validation("items", "base component does not exist");
            }
        }
        SalaryCalculator.validateStructure(r.items().stream().map(i -> toItem(i, components)).toList());
        jdbc.sql("delete from payflow.salary_structure_items where company_id = :c and structure_version_id = :v")
                .param("c", companyId).param("v", versionId).update();
        int order = 10;
        for (ItemRequest item : r.items()) {
            boolean balancing = "BALANCING".equals(item.calculationType());
            jdbc.sql("""
                    insert into payflow.salary_structure_items (company_id, structure_version_id, component_id, calculation_type, value,
                        base_component_id, sort_order)
                    values (:c, :v, :comp, :calc, :value, :base, :order)
                    """).param("c", companyId).param("v", versionId).param("comp", item.componentId())
                    .param("calc", item.calculationType()).param("value", balancing ? null : item.value())
                    .param("base", "PERCENT_OF_COMPONENT".equals(item.calculationType()) ? item.baseComponentId() : null)
                    .param("order", item.sortOrder() == null ? order : item.sortOrder()).update();
            order += 10;
        }
        jdbc.sql("update payflow.salary_structure_versions set version = version + 1 where company_id = :c and id = :v")
                .param("c", companyId).param("v", versionId).update();
        audit.record("SALARY_STRUCTURE_ITEMS_REPLACED", "SALARY_STRUCTURE", structureId, null,
                Map.of("versionId", versionId.toString(), "items", r.items().size()));
        return get(companyId, structureId);
    }

    @Transactional
    public StructureView activate(UUID companyId, UUID versionId, UUID actor, long expectedVersion) {
        UUID structureId = draftStructure(companyId, versionId, expectedVersion);
        List<Item> items = calculatorItems(companyId, versionId);
        SalaryCalculator.validateStructure(items);
        Optional<LocalDate> activeFrom = jdbc.sql("""
                select effective_from from payflow.salary_structure_versions where company_id = :c and structure_id = :s and status = 'ACTIVE'
                """).param("c", companyId).param("s", structureId).query(LocalDate.class).optional();
        LocalDate draftFrom = jdbc.sql("select effective_from from payflow.salary_structure_versions where company_id = :c and id = :v")
                .param("c", companyId).param("v", versionId).query(LocalDate.class).single();
        if (activeFrom.isPresent() && !draftFrom.isAfter(activeFrom.get())) {
            throw ApiException.rule("STRUCTURE_EFFECTIVE_DATE", "The new version must take effect after " + activeFrom.get());
        }
        jdbc.sql("""
                update payflow.salary_structure_versions set status = 'RETIRED', version = version + 1
                where company_id = :c and structure_id = :s and status = 'ACTIVE'
                """).param("c", companyId).param("s", structureId).update();
        jdbc.sql("""
                update payflow.salary_structure_versions set status = 'ACTIVE', activated_by = :u, activated_at = now(), version = version + 1
                where company_id = :c and id = :v and status = 'DRAFT'
                """).param("u", actor).param("c", companyId).param("v", versionId).update();
        audit.record("SALARY_STRUCTURE_ACTIVATED", "SALARY_STRUCTURE", structureId, null, Map.of("versionId", versionId.toString()));
        return get(companyId, structureId);
    }

    @Transactional
    public StructureView discardDraft(UUID companyId, UUID versionId, long expectedVersion) {
        UUID structureId = draftStructure(companyId, versionId, expectedVersion);
        jdbc.sql("delete from payflow.salary_structure_versions where company_id = :c and id = :v and status = 'DRAFT'")
                .param("c", companyId).param("v", versionId).update();
        audit.record("SALARY_STRUCTURE_DRAFT_DISCARDED", "SALARY_STRUCTURE", structureId);
        return get(companyId, structureId);
    }

    @Transactional
    public StructureView makeDefault(UUID companyId, UUID structureId, long expectedVersion) {
        StructureView structure = get(companyId, structureId);
        Long current = jdbc.sql("select version from payflow.salary_structures where company_id = :c and id = :s for update")
                .param("c", companyId).param("s", structureId).query(Long.class).single();
        if (current != expectedVersion) {
            throw ApiException.conflict("STALE_UPDATE", "The structure changed since you loaded it; reload and try again");
        }
        if (structure.versions().stream().noneMatch(v -> "ACTIVE".equals(v.status()))) {
            throw ApiException.rule("STRUCTURE_NOT_ACTIVE", "Activate a version before making this the default structure");
        }
        jdbc.sql("update payflow.salary_structures set is_default = false, version = version + 1 where company_id = :c and is_default and id <> :s")
                .param("c", companyId).param("s", structureId).update();
        jdbc.sql("update payflow.salary_structures set is_default = true, version = version + 1 where company_id = :c and id = :s")
                .param("c", companyId).param("s", structureId).update();
        audit.record("SALARY_STRUCTURE_DEFAULT_CHANGED", "SALARY_STRUCTURE", structureId);
        return get(companyId, structureId);
    }

    @Transactional(readOnly = true)
    public Breakdown preview(UUID companyId, UUID versionId, PreviewRequest r) {
        exists(companyId, versionId);
        return SalaryCalculator.compute(r.annualCtc(), calculatorItems(companyId, versionId), normalize(r.overrides()));
    }

    @Transactional(readOnly = true)
    public List<Item> calculatorItems(UUID companyId, UUID versionId) {
        return jdbc.sql("""
                select c.code, c.name, c.kind, i.calculation_type, i.value, b.code as base_code, i.sort_order, c.prorated
                from payflow.salary_structure_items i
                join payflow.salary_components c on c.company_id = i.company_id and c.id = i.component_id
                left join payflow.salary_components b on b.company_id = i.company_id and b.id = i.base_component_id
                where i.company_id = :c and i.structure_version_id = :v
                order by i.sort_order, c.code
                """).param("c", companyId).param("v", versionId)
                .query((rs, n) -> new Item(rs.getString("code"), rs.getString("name"), Kind.valueOf(rs.getString("kind")),
                        CalcType.valueOf(rs.getString("calculation_type")), rs.getBigDecimal("value"), rs.getString("base_code"),
                        rs.getInt("sort_order"), rs.getBoolean("prorated")))
                .list();
    }

    @Transactional(readOnly = true)
    public Optional<UUID> defaultVersionOn(UUID companyId, LocalDate date) {
        return jdbc.sql("""
                select v.id from payflow.salary_structure_versions v
                join payflow.salary_structures s on s.company_id = v.company_id and s.id = v.structure_id
                where v.company_id = :c and s.is_default and v.status in ('ACTIVE', 'RETIRED') and v.effective_from <= :d
                order by v.effective_from desc limit 1
                """).param("c", companyId).param("d", date).query(UUID.class).optional();
    }

    @Transactional(readOnly = true)
    public Optional<UUID> versionInEffect(UUID companyId, UUID anyVersionOfStructure, LocalDate date) {
        return jdbc.sql("""
                select v.id from payflow.salary_structure_versions v
                where v.company_id = :c and v.status in ('ACTIVE', 'RETIRED') and v.effective_from <= :d
                  and v.structure_id = (select structure_id from payflow.salary_structure_versions where company_id = :c and id = :v)
                order by v.effective_from desc limit 1
                """).param("c", companyId).param("v", anyVersionOfStructure).param("d", date).query(UUID.class).optional();
    }

    public static Map<String, BigDecimal> normalize(Map<String, BigDecimal> overrides) {
        Map<String, BigDecimal> result = new HashMap<>();
        if (overrides != null) {
            overrides.forEach((k, v) -> result.put(k.trim().toUpperCase(Locale.ROOT), v));
        }
        return result;
    }

    private void exists(UUID companyId, UUID versionId) {
        jdbc.sql("select 1 from payflow.salary_structure_versions where company_id = :c and id = :v")
                .param("c", companyId).param("v", versionId).query(Integer.class).optional()
                .orElseThrow(() -> ApiException.notFound("Salary structure version"));
    }

    private UUID draftStructure(UUID companyId, UUID versionId, long expectedVersion) {
        record Row(UUID structureId, String status, long version) {
        }
        Row row = jdbc.sql("select structure_id, status, version from payflow.salary_structure_versions where company_id = :c and id = :v for update")
                .param("c", companyId).param("v", versionId)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3))).optional()
                .orElseThrow(() -> ApiException.notFound("Salary structure version"));
        if (!"DRAFT".equals(row.status())) {
            throw ApiException.conflict("IMMUTABLE_RECORD", "Only draft versions can change; create a new draft instead");
        }
        if (row.version() != expectedVersion) {
            throw ApiException.conflict("STALE_UPDATE", "The draft was changed by someone else; reload and try again");
        }
        return row.structureId();
    }

    private UUID insertDraft(UUID companyId, UUID structureId, int versionNo, LocalDate from, String notes, UUID actor) {
        return jdbc.sql("""
                insert into payflow.salary_structure_versions (company_id, structure_id, version_no, effective_from, status, notes, created_by)
                values (:c, :s, :n, :from, 'DRAFT', :notes, :u) returning id
                """).param("c", companyId).param("s", structureId).param("n", versionNo).param("from", from)
                .param("notes", notes == null || notes.isBlank() ? null : notes.trim()).param("u", actor).query(UUID.class).single();
    }

    private List<ItemView> items(UUID companyId, UUID versionId) {
        return jdbc.sql("""
                select i.component_id, c.code, c.name, c.kind, i.calculation_type, i.value, i.base_component_id, b.code as base_code, i.sort_order
                from payflow.salary_structure_items i
                join payflow.salary_components c on c.company_id = i.company_id and c.id = i.component_id
                left join payflow.salary_components b on b.company_id = i.company_id and b.id = i.base_component_id
                where i.company_id = :c and i.structure_version_id = :v order by i.sort_order, c.code
                """).param("c", companyId).param("v", versionId)
                .query((rs, n) -> new ItemView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getBigDecimal(6), rs.getObject(7, UUID.class), rs.getString(8), rs.getInt(9)))
                .list();
    }

    private Map<UUID, Map<String, Object>> components(UUID companyId) {
        Map<UUID, Map<String, Object>> map = new HashMap<>();
        jdbc.sql("select id, code, name, kind, status, prorated from payflow.salary_components where company_id = :c")
                .param("c", companyId)
                .query((rs, n) -> map.put(rs.getObject(1, UUID.class), Map.of("code", rs.getString(2), "name", rs.getString(3),
                        "kind", rs.getString(4), "status", rs.getString(5), "prorated", rs.getBoolean(6))))
                .list();
        return map;
    }

    private static Item toItem(ItemRequest i, Map<UUID, Map<String, Object>> components) {
        Map<String, Object> c = components.get(i.componentId());
        Map<String, Object> base = i.baseComponentId() == null ? null : components.get(i.baseComponentId());
        return new Item((String) c.get("code"), (String) c.get("name"), Kind.valueOf((String) c.get("kind")),
                CalcType.valueOf(i.calculationType()), "BALANCING".equals(i.calculationType()) ? null : i.value(),
                base == null ? null : (String) base.get("code"), i.sortOrder() == null ? 100 : i.sortOrder(), (Boolean) c.get("prorated"));
    }

    private static void firstOfMonth(LocalDate date) {
        if (date.getDayOfMonth() != 1) {
            throw ApiException.validation("effectiveFrom", "must be the first day of a month");
        }
    }
}
