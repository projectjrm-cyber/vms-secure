package com.vms.service;

import com.vms.config.SessionAccessInterceptor;
import com.vms.controller.AuthController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

@Service
@Profile("centralized")
public class CentralReportingService {
    private static final String FILTERS = """
            FROM visitors v
            JOIN offices o ON o.id = v.office_id
            LEFT JOIN officer_tenures t ON t.id = v.officer_tenure_id
            WHERE (CAST(:office AS bigint) IS NULL OR o.id = :office)
              AND (:officeType = 'ALL' OR o.office_type = :officeType)
              AND (CAST(:division AS bigint) IS NULL OR o.active AND o.unit_id IN (
                  SELECT unit_id FROM reporting_unit_tree(:division, false)
                  WHERE EXISTS (SELECT 1 FROM organizational_units WHERE id = :division AND division_root)))
              AND (CAST(:unit AS bigint) IS NULL OR o.unit_id IN (
                  SELECT unit_id FROM reporting_unit_tree(:unit, :descendantsOnly)))
              AND (CAST(:fromDate AS date) IS NULL OR v.check_in_time >= CAST(:fromDate AS date))
              AND (CAST(:toDate AS date) IS NULL OR v.check_in_time < CAST(:toDate AS date) + INTERVAL '1 day')
              AND (:tenure = 'ALL' OR :tenure = 'CURRENT' AND t.id IS NOT NULL AND t.ends_on IS NULL
                                   OR :tenure = 'PREVIOUS' AND t.ends_on IS NOT NULL)
              AND (CAST(:assignedTenure AS bigint) IS NULL OR v.officer_tenure_id = :assignedTenure)
            """;
    private static final String HISTORY = """
            AND (:superAdmin OR o.id IN (SELECT office_id FROM authorized_reporting_offices(:actor, 'HISTORY')) OR EXISTS (
                SELECT 1 FROM historical_access_grants g
                WHERE g.user_id = :actor AND (g.office_id = o.id OR (g.office_id IS NULL AND :superAdmin))
                  AND (:superAdmin OR EXISTS (SELECT 1 FROM authorized_reporting_offices(:actor, 'REPORT')))
                  AND g.permission = CASE WHEN t.id IS NOT NULL AND t.ends_on IS NULL
                                          THEN 'CURRENT_HISTORY' ELSE 'PREVIOUS_HISTORY' END
                  AND g.revoked_at IS NULL AND (g.expires_at IS NULL OR g.expires_at > now())
            ))
            """;
    private static final String REPORT = """
            AND (:reportAdmin OR o.id IN (SELECT office_id FROM authorized_reporting_offices(:reportActor, 'REPORT')))
            """;
    private static final String HISTORY_FILTERS = """
            AND (CAST(:visitId AS bigint) IS NULL OR v.id = :visitId)
            AND (CAST(:profile AS bigint) IS NULL OR v.visitor_profile_id = :profile)
            AND (:mobile = '' OR v.mobile_number = :mobile OR v.legacy_normalized_mobile = :mobile OR EXISTS (
                SELECT 1 FROM visitor_profiles p WHERE p.id = v.visitor_profile_id AND p.normalized_mobile = :mobile))
            AND (:name = '' OR strpos(lower(v.full_name), lower(:name)) > 0)
            AND (:officer = '' OR strpos(lower(coalesce(v.officer_name_snapshot, v.contact_person)), lower(:officer)) > 0)
            AND (:station = '' OR strpos(lower(v.police_station), lower(:station)) > 0)
            AND (:status = '' OR v.status = :status OR v.officer_decision = :status)
            """;
    private static final String EXPORT_ACCESS = """
            AND (:superAdmin OR o.id IN (SELECT office_id FROM authorized_reporting_offices(:actor, 'EXPORT_HISTORY')))
            """;
    private static final String ROWS = """
            SELECT v.id, v.office_id, v.visitor_profile_id AS profile_id, v.full_name, v.mobile_number,
                   coalesce(v.office_name_snapshot, o.name) AS office_name,
                   coalesce(v.officer_name_snapshot, v.contact_person) AS officer_name,
                   v.officer_designation_snapshot AS designation, v.officer_tenure_id AS tenure_id,
                   t.starts_on AS tenure_start, t.ends_on AS tenure_end,
                   CASE WHEN t.id IS NULL THEN 'UNKNOWN' WHEN t.ends_on IS NULL THEN 'CURRENT' ELSE 'PREVIOUS' END AS incumbent,
                   v.police_station, v.purpose, v.status, v.officer_decision, v.rejection_reason,
                   v.remarks, v.visit_outcome, v.follow_up, v.check_in_time, v.check_out_time
            """;
    private final JdbcClient jdbc;
    private final OfficeVisitorAccess access;

    private final String referenceRoot;

    public CentralReportingService(JdbcClient jdbc, OfficeVisitorAccess access,
            @org.springframework.beans.factory.annotation.Value("${vms.release.reference-root:}") String referenceRoot) {
        this.jdbc = jdbc;
        this.access = access;
        this.referenceRoot = referenceRoot;
    }

    public Options options(HttpServletRequest request) {
        Actor actor = actor(request);
        boolean history = mayReadHistory(actor);
        List<OfficeOption> offices = jdbc.sql("""
                SELECT o.id, o.name, o.office_type, f.name AS officer_name, o.unit_id,
                    (:admin OR o.id IN (SELECT office_id FROM authorized_reporting_offices(:actor, 'REPORT'))) AS reportable
                FROM offices o
                LEFT JOIN officer_tenures t ON t.office_id = o.id AND t.ends_on IS NULL
                LEFT JOIN officers f ON f.id = t.officer_id
                WHERE o.active AND (:admin OR o.id IN (SELECT office_id FROM authorized_reporting_offices(:actor, 'REPORT'))
                    OR o.id IN (SELECT office_id FROM authorized_reporting_offices(:actor, 'HISTORY'))
                    OR EXISTS (SELECT 1 FROM historical_access_grants g
                        WHERE g.user_id = :actor AND g.office_id = o.id AND g.revoked_at IS NULL
                          AND (g.expires_at IS NULL OR g.expires_at > now())))
                ORDER BY o.name, o.id
                """).param("admin", actor.superAdmin()).param("actor", actor.id()).query(OfficeOption.class).list();
        List<Long> unitIds = offices.stream().map(OfficeOption::unitId).filter(java.util.Objects::nonNull).distinct().toList();
        List<UnitOption> units = unitIds.isEmpty() ? List.of() : jdbc.sql("""
                WITH RECURSIVE ancestors(id, name, parent_id, division_root) AS (
                    SELECT id, name, parent_id, division_root FROM organizational_units WHERE id IN (:ids) AND active
                    UNION SELECT u.id, u.name, u.parent_id, u.division_root FROM organizational_units u
                        JOIN ancestors a ON a.parent_id = u.id WHERE u.active
                )
                SELECT id, name, parent_id, division_root FROM ancestors ORDER BY name, id
                """).param("ids", unitIds).query(UnitOption.class).list();
        Long operatingOffice = actor.scope() == null ? null : actor.scope().officeId();
        Long releaseDivision = referenceRoot.isBlank() ? null : jdbc.sql("""
                SELECT u.id FROM offices o JOIN organizational_units u ON u.id = o.unit_id
                WHERE o.code = :code AND o.active AND u.active AND u.division_root
                """).param("code", referenceRoot).query(Long.class).optional().orElse(null);
        return new Options(actor.superAdmin(), history, actor.superAdmin() || hasOrganizationalPermission(actor.id(), "EXPORT_HISTORY"),
                offices, units, operatingOffice, releaseDivision, !referenceRoot.isBlank(),
                operatingOffice != null && "OFFICER".equals(request.getSession(false)
                        .getAttribute(AuthController.STAFF_ROLE_SESSION_ATTRIBUTE)));
    }

    public Dashboard dashboard(HttpServletRequest request, Filters filters) {
        Actor actor = actor(request);
        assertDivisionAccess(actor, filters.divisionId());
        Filters bounded = bound(actor, filters);
        LocalDate today = LocalDate.now(DailyVisitorCheckout.ZONE_ID);
        var totals = reportQuery(actor,"""
                SELECT count(*) AS visits,
                    count(*) FILTER (WHERE CAST(v.check_in_time AS date) = :today) AS today,
                    count(*) FILTER (WHERE v.status = 'PENDING' AND v.check_out_time IS NULL) AS pending,
                    count(*) FILTER (WHERE coalesce(v.officer_decision, v.status) = 'APPROVED') AS approved,
                    count(*) FILTER (WHERE coalesce(v.officer_decision, v.status) = 'REJECTED') AS rejected,
                    count(*) FILTER (WHERE v.check_out_time IS NULL AND v.status IN ('APPROVED','PENDING')) AS inside,
                    count(*) FILTER (WHERE v.check_in_time IS NOT NULL) AS checked_in,
                    count(*) FILTER (WHERE v.check_out_time IS NOT NULL) AS checked_out,
                    count(*) FILTER (WHERE v.status IN ('COMPLETED', 'CHECKED_OUT')) AS completed,
                    count(*) FILTER (WHERE CAST(v.check_out_time AS date) = :today) AS today_exits,
                    count(*) FILTER (WHERE v.previous_visit_count > 0) AS repeat_visits
                """ + FILTERS + REPORT, bounded).param("today", today).query(Totals.class).single();
        String chartDate = "";
        List<Bucket> hourly = reportQuery(actor,"""
                SELECT CAST(greatest(9, least(17, extract(hour FROM v.check_in_time))) AS integer) AS hour,
                       count(*) AS total
                """ + FILTERS + REPORT + chartDate + " GROUP BY 1 ORDER BY 1", bounded)
                .param("today", today).query(Bucket.class).list();
        List<Purpose> purposes = reportQuery(actor,"""
                SELECT CASE WHEN v.purpose IN ('Official Meeting', 'Document Verification', 'Investigation Related', 'Legal Consultation')
                                THEN 'Official Work'
                            WHEN v.purpose = 'Personal Meeting' THEN 'Meeting' ELSE 'Other' END AS name,
                       count(*) AS total
                """ + FILTERS + REPORT + chartDate + " GROUP BY 1 ORDER BY name", bounded)
                .param("today", today).query(Purpose.class).list();
        List<Recent> recent = reportQuery(actor, """
                SELECT CASE WHEN rights.can_read THEN v.id END AS id,
                       CASE WHEN rights.can_read THEN v.full_name END AS full_name,
                       CASE WHEN rights.can_read THEN v.purpose END AS purpose,
                       coalesce(v.officer_tenure_id = :operatingTenure, false) AS may_checkout,
                       v.status, v.check_in_time, v.check_out_time, o.name AS office_name
                """ + FILTERS.replace("WHERE (CAST(:office", """
                CROSS JOIN LATERAL (
                    SELECT :reportAdmin OR v.officer_tenure_id = :operatingTenure OR v.officer_tenure_id = :assignedTenure
                        OR o.id IN (SELECT office_id FROM authorized_reporting_offices(:reportActor, 'HISTORY')) AS can_read
                ) rights
                WHERE (CAST(:office""") + REPORT + " ORDER BY v.check_in_time DESC NULLS LAST, v.id DESC LIMIT 5", bounded)
                .param("operatingTenure", actor.scope() == null ? null : actor.scope().tenureId(), java.sql.Types.BIGINT)
                .query(Recent.class).list();
        return new Dashboard(totals, hourly, purposes, recent);
    }

    @Transactional
    public Dashboard aggregateExport(HttpServletRequest request, Filters filters) {
        Actor actor = actor(request);
        Filters scope = bound(actor, filters);
        Dashboard results = dashboard(request, scope);
        audit(actor.id(), scope.officeId(), "VISITOR_REPORT_EXPORTED", "OFFICE", scope.officeId(),
                "officeType=" + scope.officeType() + ", tenure=" + scope.tenure()
                        + ", from=" + scope.from() + ", to=" + scope.to());
        return results;
    }

    @Transactional
    public Page history(HttpServletRequest request, Filters filters, Search search, int page, int size, boolean ascending) {
        Actor actor = requireHistory(request);
        if (page < 0 || page > 100_000 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid page or page size");
        }
        filters.validate();
        assertDivisionAccess(actor, filters.divisionId());
        search = search.normalize();
        if (!actor.superAdmin() && search.mobile().isEmpty() && search.profileId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter the visitor mobile number");
        }
        String sql = FILTERS + HISTORY + HISTORY_FILTERS;
        long total = historyQuery("SELECT count(*) " + sql, filters, actor, search).query(Long.class).single();
        String order = ascending ? " ORDER BY v.check_in_time ASC NULLS LAST, v.id ASC"
                : " ORDER BY v.check_in_time DESC NULLS LAST, v.id DESC";
        List<HistoricalVisit> entries = historyQuery(ROWS + sql + order + " LIMIT :size OFFSET :offset", filters, actor, search)
                .param("size", size).param("offset", (long) page * size).query(HistoricalVisit.class).list();
        audit(actor.id(), filters.officeId(), "VISITOR_HISTORY_SEARCHED", "VISITOR_PROFILE", search.profileId(),
                summary(filters, search, page, total));
        entries.forEach(row -> audit(actor.id(), row.officeId(), "HISTORICAL_VISIT_READ", "VISIT", row.id(), null));
        ProfileSummary profile = search.profileId() == null ? null : profileSummary(actor, search.profileId());
        return new Page(entries, total, page, size, profile);
    }

    @Transactional
    public HistoricalVisit detail(HttpServletRequest request, Long id) {
        Actor actor = requireHistory(request);
        Search search = new Search(id, null, "", "", "", "", "");
        HistoricalVisit result = historyQuery(ROWS + FILTERS + HISTORY + HISTORY_FILTERS, Filters.all(), actor, search)
                .query(HistoricalVisit.class).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        audit(actor.id(), result.officeId(), "HISTORICAL_VISIT_READ", "VISIT", id, null);
        return result;
    }

    @Transactional
    public List<HistoricalVisit> export(HttpServletRequest request, Filters filters, Search search) {
        Actor actor = requireHistory(request);
        if (!actor.superAdmin() && !hasOrganizationalPermission(actor.id(), "EXPORT_HISTORY")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        filters.validate();
        assertDivisionAccess(actor, filters.divisionId());
        search = search.normalize();
        List<HistoricalVisit> entries = historyQuery(ROWS + FILTERS + HISTORY + HISTORY_FILTERS + EXPORT_ACCESS
                + " ORDER BY v.check_in_time DESC NULLS LAST, v.id DESC LIMIT 5001", filters, actor, search)
                .query(HistoricalVisit.class).list();
        if (entries.size() > 5000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Narrow the filters to export at most 5,000 visits");
        }
        audit(actor.id(), filters.officeId(), "VISITOR_HISTORY_EXPORTED", "VISITOR_PROFILE", search.profileId(),
                summary(filters, search, 0, entries.size()));
        return entries;
    }

    private ProfileSummary profileSummary(Actor actor, Long profileId) {
        return historyQuery("""
                SELECT max(p.full_name) AS name, max(p.normalized_mobile) AS mobile, count(*) AS total_visits,
                    count(*) FILTER (WHERE o.office_type = 'COMMISSIONER') AS commissioner_visits,
                    count(*) FILTER (WHERE o.office_type = 'DCP') AS dcp_visits,
                    count(*) FILTER (WHERE t.id IS NOT NULL AND t.ends_on IS NULL) AS current_visits,
                    count(*) FILTER (WHERE t.ends_on IS NOT NULL) AS previous_visits,
                    count(DISTINCT o.id) AS offices_visited
                """ + FILTERS.replace("LEFT JOIN officer_tenures", "JOIN visitor_profiles p ON p.id = v.visitor_profile_id LEFT JOIN officer_tenures")
                + HISTORY + HISTORY_FILTERS + " HAVING count(*) > 0", Filters.all(), actor,
                new Search(null, profileId, "", "", "", "", "")).query(ProfileSummary.class).optional().orElse(null);
    }

    private JdbcClient.StatementSpec reportQuery(Actor actor, String sql, Filters filter) {
        return query(sql, filter).param("reportActor", actor.id()).param("reportAdmin", actor.superAdmin());
    }

    private JdbcClient.StatementSpec query(String sql, Filters filter) {
        return jdbc.sql(sql).param("office", filter.officeId(), java.sql.Types.BIGINT)
                .param("officeType", filter.officeType()).param("tenure", filter.tenure())
                .param("unit", filter.unitId(), java.sql.Types.BIGINT)
                .param("division", filter.divisionId(), java.sql.Types.BIGINT).param("descendantsOnly", filter.descendantsOnly())
                .param("fromDate", filter.from(), java.sql.Types.DATE).param("toDate", filter.to(), java.sql.Types.DATE)
                .param("assignedTenure", filter.assignedTenure(), java.sql.Types.BIGINT);
    }

    private JdbcClient.StatementSpec historyQuery(String sql, Filters filter, Actor actor, Search search) {
        return query(sql, filter).param("actor", actor.id()).param("superAdmin", actor.superAdmin())
                .param("visitId", search.visitId(), java.sql.Types.BIGINT).param("profile", search.profileId(), java.sql.Types.BIGINT)
                .param("mobile", search.mobile()).param("name", search.name()).param("officer", search.officer())
                .param("station", search.station()).param("status", search.status());
    }

    private Filters bound(Actor actor, Filters requested) {
        requested.validate();
        if (actor.superAdmin()) return requested;
        boolean supervisory = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM organizational_permissions WHERE user_id = :user AND operation = 'REPORT')
                """).param("user", actor.id()).query(Boolean.class).single();
        if (supervisory) return requested;
        if (actor.scope() == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var ownOffice = actor.operational().stream().filter(scope -> scope.officeId().equals(requested.officeId()))
                .findFirst().orElse(actor.scope());
        Long officeId = requested.divisionId() != null || requested.unitId() != null
                ? requested.officeId() == null ? ownOffice.officeId() : requested.officeId() : ownOffice.officeId();
        return new Filters(officeId, "ALL", "CURRENT", requested.from(), requested.to(), ownOffice.tenureId(),
                requested.unitId(), requested.divisionId(), requested.descendantsOnly());
    }

    private Actor actor(HttpServletRequest request) {
        var session = request.getSession(false);
        Long id = session == null ? null : (Long) session.getAttribute(SessionAccessInterceptor.USER_ID);
        if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        boolean superAdmin = "SUPER_ADMIN".equalsIgnoreCase((String) session.getAttribute(AuthController.STAFF_ROLE_SESSION_ATTRIBUTE));
        if (superAdmin) return new Actor(id, true, null, List.of());
        var offices = access.operationalOffices(request);
        boolean explicit = request.getHeader("X-VMS-Office") != null || request.getParameter("operatingOffice") != null;
        var scope = offices.isEmpty() ? null : explicit || offices.size() == 1 ? access.requireScope(request) : offices.get(0);
        return new Actor(id, false, scope, offices);
    }

    private Actor requireHistory(HttpServletRequest request) {
        Actor actor = actor(request);
        if (!mayReadHistory(actor)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "History access requires an authorized grant");
        return actor;
    }

    private void assertDivisionAccess(Actor actor, Long division) {
        if (division == null || actor.superAdmin()) return;
        boolean allowed = jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM organizational_units d
                  JOIN reporting_unit_tree(d.id, false) subtree ON true
                  JOIN offices o ON o.unit_id = subtree.unit_id AND o.active
                  WHERE d.id = :division AND d.division_root AND (
                    o.id IN (SELECT office_id FROM authorized_reporting_offices(:actor, 'REPORT'))
                    OR o.id IN (SELECT office_id FROM authorized_reporting_offices(:actor, 'HISTORY'))
                    OR EXISTS (SELECT 1 FROM historical_access_grants g WHERE g.user_id = :actor
                        AND g.office_id = o.id AND g.revoked_at IS NULL AND (g.expires_at IS NULL OR g.expires_at > now()))))
                """).param("division", division).param("actor", actor.id()).query(Boolean.class).single();
        if (!allowed) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Division is outside your authorized scope");
    }

    private boolean mayReadHistory(Actor actor) {
        return actor.superAdmin() || hasOrganizationalPermission(actor.id(), "HISTORY")
                || hasGrant(actor.id(), "CURRENT_HISTORY") || hasGrant(actor.id(), "PREVIOUS_HISTORY");
    }

    private boolean hasOrganizationalPermission(Long actor, String operation) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM authorized_reporting_offices(:actor, :operation))")
                .param("actor", actor).param("operation", operation).query(Boolean.class).single();
    }

    private boolean hasGrant(Long actor, String permission) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM historical_access_grants WHERE user_id = :actor
                    AND permission = :permission AND revoked_at IS NULL
                    AND (expires_at IS NULL OR expires_at > now()))
                """).param("actor", actor).param("permission", permission).query(Boolean.class).single();
    }

    private void audit(Long actor, Long office, String action, String type, Long record, String scope) {
        jdbc.sql("""
                INSERT INTO audit_events(actor_user_id, actor_type, action, office_id, record_type, record_id, scope_summary)
                VALUES (:actor, 'USER', :action, :office, :type, :record, :scope)
                """).param("actor", actor).param("action", action).param("office", office, java.sql.Types.BIGINT)
                .param("type", type).param("record", record, java.sql.Types.BIGINT)
                .param("scope", scope, java.sql.Types.VARCHAR).update();
    }

    private String summary(Filters f, Search search, int page, long total) {
        return "officeType=" + f.officeType() + ", tenure=" + f.tenure() + ", from=" + f.from() + ", to=" + f.to()
                + ", mobileFilter=" + !search.mobile().isEmpty() + ", nameFilter=" + !search.name().isEmpty()
                + ", officerFilter=" + !search.officer().isEmpty() + ", stationFilter=" + !search.station().isEmpty()
                + ", status=" + search.status() + ", page=" + page + ", rows=" + total;
    }

    private record Actor(Long id, boolean superAdmin, OfficeVisitorAccess.Scope scope,
                         List<OfficeVisitorAccess.Scope> operational) {}
    public record Filters(Long officeId, String officeType, String tenure, LocalDate from, LocalDate to, Long assignedTenure, Long unitId, Long divisionId, boolean descendantsOnly) {
        public Filters(Long officeId, String officeType, String tenure, LocalDate from, LocalDate to, Long assignedTenure) {
            this(officeId, officeType, tenure, from, to, assignedTenure, null, null, false);
        }
        public static Filters all() { return new Filters(null, "ALL", "ALL", null, null, null); }
        void validate() {
            if (!List.of("ALL", "COMMISSIONER", "DCP", "OTHER").contains(officeType)
                    || !List.of("ALL", "CURRENT", "PREVIOUS").contains(tenure)
                    || from != null && to != null && from.isAfter(to)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid office, tenure or date filter");
            }
        }
    }
    public record Search(Long visitId, Long profileId, String mobile, String name, String officer, String station, String status) {
        Search normalize() {
            String normalized = text(mobile).replaceAll("[^0-9]", "");
            if (!text(mobile).isEmpty()) {
                if (normalized.length() == 10) normalized = "91" + normalized;
                if (normalized.length() != 12 || !normalized.startsWith("91")) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid mobile number");
                }
                normalized = "+" + normalized;
            }
            String cleanStatus = text(status).toUpperCase(Locale.ROOT);
            if (!List.of("", "PENDING", "APPROVED", "REJECTED", "COMPLETED", "CHECKED_OUT", "MEET_PA").contains(cleanStatus)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid visit status");
            }
            return new Search(visitId, profileId, normalized, text(name), text(officer), text(station), cleanStatus);
        }
        private static String text(String value) {
            String clean = value == null ? "" : value.strip();
            if (clean.length() > 150) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Search text is too long");
            return clean;
        }
    }
    public record Options(boolean superAdmin, boolean mayReadHistory, boolean mayExportHistory, List<OfficeOption> offices,
                          List<UnitOption> units, Long operatingOffice, Long releaseDivision, boolean singleDivision, boolean mayReadOfficeActivity) {}
    public record OfficeOption(Long id, String name, String officeType, String officerName, Long unitId, boolean reportable) {}
    public record UnitOption(Long id, String name, Long parentId, boolean divisionRoot) {}
    public record Totals(long visits,long today,long pending,long approved,long rejected,long inside,long checkedIn,long checkedOut,long completed,long todayExits,long repeatVisits) {}
    public record Bucket(int hour,long total) {}
    public record Purpose(String name,long total) {}
    public record Recent(Long id,String fullName,String purpose,String status,LocalDateTime checkInTime,LocalDateTime checkOutTime,String officeName,boolean mayCheckout) {}
    public record Dashboard(Totals totals,List<Bucket> hourly,List<Purpose> purposes,List<Recent> recent) {}
    public record HistoricalVisit(Long id,Long officeId,Long profileId,String fullName,String mobileNumber,String officeName,String officerName,
                                  String designation,Long tenureId,LocalDate tenureStart,LocalDate tenureEnd,String incumbent,
                                  String policeStation,String purpose,String status,String officerDecision,String rejectionReason,
                                  String remarks,String visitOutcome,String followUp,LocalDateTime checkInTime,LocalDateTime checkOutTime) {}
    public record ProfileSummary(String name,String mobile,long totalVisits,long commissionerVisits,long dcpVisits,
                                 long currentVisits,long previousVisits,long officesVisited) {}
    public record Page(List<HistoricalVisit> entries,long total,int page,int size,ProfileSummary profile) {}
}
