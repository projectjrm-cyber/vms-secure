package com.vms.controller;

import com.vms.service.CentralReportingService;
import com.vms.service.CentralReportingService.Filters;
import com.vms.service.CentralReportingService.Search;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@Profile("centralized")
@RequestMapping("/api/reporting")
public class CentralReportingController {
    private final CentralReportingService reports;

    public CentralReportingController(CentralReportingService reports) {
        this.reports = reports;
    }

    @GetMapping("/options")
    public CentralReportingService.Options options(HttpServletRequest request) {
        return reports.options(request);
    }

    @GetMapping("/dashboard")
    public CentralReportingService.Dashboard dashboard(HttpServletRequest request, @RequestParam Map<String,String> params) {
        return reports.dashboard(request, filters(params));
    }

    @GetMapping("/history")
    public CentralReportingService.Page history(HttpServletRequest request, @RequestParam Map<String,String> params,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "false") boolean ascending) {
        return reports.history(request, filters(params), search(params), page, size, ascending);
    }

    @GetMapping("/history/{id}")
    public CentralReportingService.HistoricalVisit detail(HttpServletRequest request, @PathVariable Long id) {
        return reports.detail(request, id);
    }

    @GetMapping("/history/export")
    public ResponseEntity<String> export(HttpServletRequest request, @RequestParam Map<String,String> params) {
        var entries = reports.export(request, filters(params), search(params));
        StringBuilder csv = new StringBuilder("Visit ID,Visitor,Mobile,Office,Officer,Designation,Tenure,Incumbent,Station,Purpose,Status,Decision,Rejection reason,Remarks,Outcome,Follow-up,Check-in,Checkout\r\n");
        for (var visit : entries) {
            csv.append(row(visit.id(), visit.fullName(), visit.mobileNumber(), visit.officeName(), visit.officerName(),
                    visit.designation(), visit.tenureId(), visit.incumbent(), visit.policeStation(), visit.purpose(),
                    visit.status(), visit.officerDecision(), visit.rejectionReason(), visit.remarks(), visit.visitOutcome(),
                    visit.followUp(), visit.checkInTime(), visit.checkOutTime()));
        }
        return download("visitor-history.csv", csv.toString());
    }

    @GetMapping("/report.csv")
    public ResponseEntity<String> aggregate(HttpServletRequest request, @RequestParam Map<String,String> params) {
        var data = reports.aggregateExport(request, filters(params));
        var totals = data.totals();
        StringBuilder csv = new StringBuilder("Metric,Value\r\n");
        csv.append(row("Total visits", totals.visits())).append(row("Today's visitors", totals.today()))
           .append(row("Approved", totals.approved())).append(row("Rejected", totals.rejected()))
           .append(row("Pending", totals.pending())).append(row("Currently inside", totals.inside()))
           .append(row("Checked in", totals.checkedIn())).append(row("Checked out", totals.checkedOut())).append(row("Today's exits", totals.todayExits()))
           .append(row("Repeat visits", totals.repeatVisits())).append(row("Completed visits", totals.completed()));
        data.hourly().forEach(bucket -> csv.append(row("Visits at hour " + bucket.hour(), bucket.total())));
        data.purposes().forEach(purpose -> csv.append(row("Purpose: " + purpose.name(), purpose.total())));
        return download("visitor-report.csv", csv.toString());
    }

    private static Filters filters(Map<String,String> params) {
        try {
            return new Filters(id(params, "officeId"), params.getOrDefault("officeType", "ALL"),
                    params.getOrDefault("tenure", "ALL"), date(params, "from"), date(params, "to"), null, id(params, "unitId"),
                    id(params, "divisionId"), Boolean.parseBoolean(params.getOrDefault("descendantsOnly", "false")));
        } catch (IllegalArgumentException | java.time.DateTimeException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid office or date");
        }
    }

    private static Search search(Map<String,String> params) {
        try {
            return new Search(null, id(params, "profileId"), params.get("mobile"), params.get("name"),
                    params.get("officer"), params.get("station"), params.get("status"));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid visitor profile");
        }
    }

    private static Long id(Map<String,String> params, String key) {
        String value = params.getOrDefault(key, "");
        return value.isBlank() ? null : Long.valueOf(value);
    }

    private static LocalDate date(Map<String,String> params, String key) {
        String value = params.getOrDefault(key, "");
        return value.isBlank() ? null : LocalDate.parse(value);
    }

    private static String row(Object... values) {
        return Arrays.stream(values).map(value -> {
            String text = value == null ? "" : value.toString();
            if (text.stripLeading().matches("(?s)^[=+@-].*") || text.matches("(?s)^[\t\r\n].*")) text = "'" + text;
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }).collect(Collectors.joining(",")) + "\r\n";
    }

    private static ResponseEntity<String> download(String name, String body) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8)).body(body);
    }
}
