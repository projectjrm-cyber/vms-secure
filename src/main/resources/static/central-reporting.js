const centralReporting = {enabled: false, options: null, filters: '', historyPage: 0, auditPage: 0};
const reportElement = id => document.getElementById(id);

async function initializeCentralReporting() {
    try {
        const response = await officeFetch('/api/reporting/options');
        if (!response.ok) return;
        centralReporting.options = await response.json();
        centralReporting.enabled = true;
        const options = centralReporting.options;
        reportElement('centralFilters').hidden = false;
        reportElement('centralOfficeFilter').hidden = options.offices.length < 2;
        reportElement('centralTenureFilter').hidden = options.offices.length < 2 && !options.superAdmin;
        reportElement('historyOfficeFilter').hidden = options.offices.length < 2 && !options.superAdmin;
        reportElement('navCentralHistory').hidden = !options.mayReadHistory;
        const activity = reportElement('navAuditLogs');
        activity.hidden = !(options.superAdmin || options.mayReadOfficeActivity);
        if (options.mayReadOfficeActivity) {
            const label = activity.querySelector('span');
            delete label.dataset.i18n;
            label.textContent = 'Office Activity';
            const heading = reportElement('auditHeading');
            delete heading.dataset.i18n;
            heading.textContent = 'Office Activity';
        }
        reportElement('historyExport').hidden = !options.mayExportHistory;
        if (options.superAdmin) {
            ['navEntry', 'navHistory'].forEach(id => { reportElement(id).hidden = true; });
            const viewAll = reportElement('recentBody').closest('section').querySelector('button');
            if (viewAll) {
                viewAll.hidden = !options.mayReadHistory;
                viewAll.onclick = () => showView('centralHistory');
            }
        }
        for (const form of [reportElement('centralFilterForm'), reportElement('centralHistoryForm')]) {
            initializeHierarchyFilters(form, options);
        }
        applyDashboardFilters();
        if (location.pathname === '/centralized-visitor-history' && options.mayReadHistory) showView('centralHistory');
        if ((location.pathname === '/audit-logs' && options.superAdmin)
            || (location.pathname === '/office-activity' && options.mayReadOfficeActivity)) showView('auditLogs');
    } catch (error) {
        console.error('Could not load reporting options', error);
    }
}

function initializeHierarchyFilters(form, options) {
    const dashboard = form.id === 'centralFilterForm';
    const units = new Map(options.units.map(unit => [String(unit.id), unit]));
    const offices = options.offices.filter(office => !dashboard || office.reportable);
    const division = form.elements.divisionId;
    const office = form.elements.office;
    const drilldown = form.querySelector('[data-subordinate-filters]');
    const lineage = id => {
        const result = [];
        for (let current = units.get(String(id)); current; current = units.get(String(current.parentId))) result.push(current);
        return result;
    };
    const belongs = (unitId, ancestorId) => lineage(unitId).some(unit => String(unit.id) === String(ancestorId));
    if (options.singleDivision) {
        const root = units.get(String(options.releaseDivision));
        const scoped = root ? offices.filter(item => belongs(item.unitId, root.id)) : [];
        division.replaceChildren(new Option('', root?.id || ''));
        division.closest('label').hidden = true;
        office.replaceChildren(new Option(root ? 'All ' + root.name + ' Offices' : 'All Authorized Offices', ''));
        const leadOffices = scoped.filter(item => item.unitId === root?.id);
        for (const item of leadOffices) office.add(new Option(item.name + ' – Own Office Only', 'office:' + item.id));
        const subordinates = scoped.filter(item => item.unitId !== root?.id);
        if (subordinates.length && (options.superAdmin || leadOffices.length)) {
            office.add(new Option('All DCP Offices', 'descendants:' + root.id));
        }
        for (const item of subordinates) office.add(new Option(item.name, 'office:' + item.id));
        const activeValue = 'office:' + options.operatingOffice;
        if (!options.superAdmin && [...office.options].some(item => item.value === activeValue)) {
            office.value = activeValue;
        }
        office.closest('label').hidden = !options.superAdmin && scoped.length <= 1;
        reportElement('centralTenureFilter').hidden = true;
        office.onchange = () => { if (dashboard) applyDashboardFilters(); };
        return;
    }
    const divisions = options.units.filter(unit => unit.divisionRoot && offices.some(o => belongs(o.unitId, unit.id)));
    division.replaceChildren(new Option('All Divisions', ''),
        ...divisions.map(unit => new Option(unit.name, unit.id)));
    division.closest('label').hidden = divisions.length === 0;
    if (!options.superAdmin) {
        const activeOffice = offices.find(item => item.id === options.operatingOffice);
        division.value = lineage(activeOffice?.unitId).find(unit => unit.divisionRoot)?.id || '';
    }

    function addDrilldown(rootId, depth = 0) {
        if (!drilldown) return;
        while (drilldown.children.length > depth) drilldown.lastElementChild.remove();
        const children = options.units.filter(unit => unit.parentId === rootId
            && offices.some(item => belongs(item.unitId, unit.id)));
        if (!children.length) return;
        const label = document.createElement('label');
        label.className = 'text-sm font-semibold';
        label.textContent = 'Subordinate Office';
        const select = document.createElement('select');
        select.className = 'cyber-input fld';
        select.dataset.subordinate = 'true';
        select.add(new Option('All in selected scope', ''));
        for (const unit of children) {
            const own = offices.filter(item => item.unitId === unit.id);
            for (const item of own) select.add(new Option(item.name + ' – Own Office Only', 'office:' + item.id));
            if (!own.length || offices.some(item => item.unitId !== unit.id && belongs(item.unitId, unit.id))) {
                select.add(new Option(unit.name + ' and subordinate offices', 'unit:' + unit.id));
            }
        }
        select.onchange = () => {
            addDrilldown(select.value.startsWith('unit:') ? Number(select.value.split(':')[1]) : null, depth + 1);
            applyDashboardFilters();
        };
        label.append(select);
        drilldown.append(label);
    }

    function populateOffices() {
        const selected = units.get(division.value);
        const visible = selected ? offices.filter(item => belongs(item.unitId, selected.id)) : offices;
        office.replaceChildren(new Option(selected ? 'All ' + selected.name + ' Offices' : 'All Authorized Offices', ''));
        if (selected && visible.some(item => item.unitId !== selected.id)) {
            office.add(new Option('All Subordinate Offices', 'descendants:' + selected.id));
        }
        for (const item of visible) {
            office.add(new Option(item.name + ' – Own Office Only', 'office:' + item.id));
            if (item.unitId && visible.some(child => child.unitId !== item.unitId && belongs(child.unitId, item.unitId))) {
                office.add(new Option(item.name + ' and subordinate offices', 'unit:' + item.unitId));
            }
        }
        office.closest('label').hidden = !options.superAdmin && visible.length < 2;
        drilldown?.replaceChildren();
    }
    populateOffices();
    if (!options.superAdmin && options.operatingOffice) {
        const value = 'office:' + options.operatingOffice;
        if (Array.from(office.options).some(option => option.value === value)) office.value = value;
    }
    division.onchange = () => {
        populateOffices();
        if (dashboard) applyDashboardFilters();
    };
    office.onchange = () => {
        const [kind, id] = office.value.split(':');
        drilldown?.replaceChildren();
        if (kind === 'unit' || kind === 'descendants') addDrilldown(Number(id));
        if (dashboard) applyDashboardFilters();
    };
}

function reportParams(form) {
    const params = new URLSearchParams();
    for (const [key, value] of new FormData(form)) {
        if (!value.trim()) continue;
        if (key === 'office' || key === 'datePreset') continue;
        else {
            params.set(key, value);
        }
    }
    const subordinate = Array.from(form.querySelectorAll('[data-subordinate]')).map(select => select.value).filter(Boolean);
    const [kind, id] = (subordinate.pop() || form.elements.office.value).split(':');
    if (kind === 'office') params.set('officeId', id);
    if (kind === 'unit' || kind === 'descendants') params.set('unitId', id);
    if (kind === 'descendants') params.set('descendantsOnly', 'true');
    return params;
}

function dashboardReportParams() {
    return centralReporting.filters;
}

let centralDashboardRequest = 0;
async function refreshCentralDashboard() {
    const id = ++centralDashboardRequest;
    const response = await officeFetch('/api/reporting/dashboard?' + dashboardReportParams());
    if (id !== centralDashboardRequest) return;
    if (!response.ok) throw new Error('Could not load the selected dashboard metrics.');
    const {totals, hourly, purposes, recent} = await response.json();
    if (id !== centralDashboardRequest) return;
    reportElement('statToday').textContent = totals.today;
    reportElement('statInside').textContent = totals.inside;
    reportElement('statExits').textContent = totals.todayExits;
    reportElement('statPending').textContent = totals.pending;
    const scopeForm = reportElement('centralFilterForm');
    const selectedId = new URLSearchParams(dashboardReportParams()).get('officeId');
    const selectedOffice = centralReporting.options.offices.find(item => String(item.id) === selectedId);
    const scopeLabel = [scopeForm.elements.divisionId, scopeForm.elements.office,
        ...scopeForm.querySelectorAll('[data-subordinate]')].filter(select => select.value && !select.closest('label').hidden)
        .map(select => select.selectedOptions[0].text).join(' → ') || 'All authorized offices';
    reportElement('centralMetricSummary').textContent = scopeLabel + ' · '
        + [scopeForm.elements.datePreset.selectedOptions[0].text, selectedOffice?.officerName].filter(Boolean).join(' · ') + ' · ' + [
        ['Total visits', totals.visits], ['Approved', totals.approved], ['Rejected', totals.rejected],
        ['Completed', totals.completed], ['Checked in', totals.checkedIn], ['Checked out', totals.checkedOut], ['Repeat visits', totals.repeatVisits]
    ].map(([label, value]) => uiText(label) + ': ' + value).join(' | ');
    renderTrend([], hourly);
    renderPurposeChart([], purposes);
    renderRecentVisitors(recent);
}

function applyDashboardFilters() {
    const form = reportElement('centralFilterForm');
    centralReporting.filters = reportParams(form).toString();
    const scope = [form.elements.divisionId, form.elements.office, ...form.querySelectorAll('[data-subordinate]')]
        .filter(select => select.value && !select.closest('label').hidden).map(select => select.selectedOptions[0].text);
    const date = form.elements.datePreset.selectedOptions[0].text;
    const summary = reportElement('centralMetricSummary');
    summary.textContent = [scope.join(' → ') || 'All authorized offices', date, 'Loading'].join(' · ');
    renderRecentVisitors([]);
    renderTrend([], []);
    renderPurposeChart([], []);
    for (const id of ['statToday', 'statInside', 'statExits', 'statPending']) reportElement(id).textContent = '—';
    refreshCentralDashboard().catch(error => { summary.textContent = error.message; });
}

const dashboardForm = reportElement('centralFilterForm');
dashboardForm.addEventListener('submit', event => {
    event.preventDefault();
    applyDashboardFilters();
});
dashboardForm.elements.datePreset.onchange = event => {
    const preset = event.target.value;
    const form = event.target.form;
    if (preset === 'CUSTOM') return;
    const date = new Date(new Intl.DateTimeFormat('en-CA', {timeZone: 'Asia/Kolkata',
        year: 'numeric', month: '2-digit', day: '2-digit'}).format(new Date()) + 'T00:00:00Z');
    const from = new Date(date);
    if (preset === 'YESTERDAY') {
        date.setUTCDate(date.getUTCDate() - 1);
        from.setTime(date.getTime());
    } else if (preset === 'WEEK') {
        from.setUTCDate(from.getUTCDate() - (from.getUTCDay() + 6) % 7);
    } else if (preset === 'MONTH') {
        from.setUTCDate(1);
    }
    form.elements.from.value = preset === 'ALL' ? '' : from.toISOString().slice(0, 10);
    form.elements.to.value = preset === 'ALL' ? '' : date.toISOString().slice(0, 10);
    applyDashboardFilters();
};
for (const field of [dashboardForm.elements.from, dashboardForm.elements.to]) {
    field.onchange = () => {
        dashboardForm.elements.datePreset.value = 'CUSTOM';
        applyDashboardFilters();
    };
}

const historyForm = reportElement('centralHistoryForm');
let historyFilters = '';
let historyProfile = null;
let historyRequest = 0;
const formatReportDate = value => value ? value.replace('T', ' ').replace(/\.\d+/, '') : '';
const reportCell = (row, value) => {
    const cell = row.insertCell();
    cell.className = 'p-3 text-sm align-top';
    cell.textContent = value ?? '';
    return cell;
};

function selectedHistoryParams() {
    const params = new URLSearchParams(centralReporting.filters);
    const local = new URLSearchParams(historyFilters);
    if (local.has('divisionId') || local.has('officeId') || local.has('unitId')) {
        for (const key of ['divisionId', 'officeId', 'unitId', 'descendantsOnly']) params.delete(key);
    }
    for (const [key, value] of local) params.set(key, value);
    return params;
}

function downloadHistory() {
    const params = selectedHistoryParams();
    if (historyProfile) params.set('profileId', historyProfile);
    window.location.href = '/api/reporting/history/export?' + params;
}

async function loadHistoryPage(page) {
    const token = ++historyRequest;
    const summary = reportElement('historySummary');
    const table = reportElement('centralHistoryRows');
    const params = selectedHistoryParams();
    params.set('page', page);
    if (historyProfile) params.set('profileId', historyProfile);
    table.replaceChildren();
    summary.textContent = 'Loading...';
    reportElement('historyPrev').disabled = true;
    reportElement('historyNext').disabled = true;
    try {
        const response = await fetch('/api/reporting/history?' + params);
        if (!response.ok) throw new Error(response.status === 403 ? 'Historical access is not authorized.' : 'Could not load history. Check the filters.');
        const result = await response.json();
        if (token !== historyRequest) return;
        centralReporting.historyPage = page;
        const profile = result.profile;
        summary.textContent = profile
            ? [profile.name + ' (' + profile.mobile + ')', 'Authorized lifetime visits: ' + profile.totalVisits,

                'Current incumbents: ' + profile.currentVisits, 'Previous incumbents: ' + profile.previousVisits,
                'Offices visited: ' + profile.officesVisited].join(' | ')
            : 'Matching visits: ' + result.total;
        reportElement('historyPageInfo').textContent = 'Page ' + (page + 1);
        reportElement('historyPrev').disabled = page === 0;
        reportElement('historyNext').disabled = (page + 1) * result.size >= result.total;
        result.entries.forEach(visit => {
            const row = table.insertRow();
            [formatReportDate(visit.checkInTime), visit.fullName, visit.officeName, [visit.officerName, visit.designation].filter(Boolean).join(' / '),
                visit.incumbent + (visit.tenureId ? ' #' + visit.tenureId : ''),
                [visit.policeStation, visit.purpose].filter(Boolean).join(' / '), visit.officerDecision || visit.status,
                [visit.rejectionReason, visit.remarks].filter(Boolean).join(' / '), visit.visitOutcome, formatReportDate(visit.checkOutTime)]
                .forEach(value => reportCell(row, value));
            const actions = reportCell(row, '');
            addReportButton(actions, 'View details', () => visitDetails(visit.id));
            if (visit.profileId && !historyProfile) {
                addReportButton(actions, 'Visitor summary', () => {
                    historyProfile = visit.profileId;
                    loadHistoryPage(0);
                });
            }
        });
    } catch (error) {
        if (token === historyRequest) summary.textContent = error.message;
    }
}

function addReportButton(cell, caption, listener) {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'recent-checkout mr-2';
    button.textContent = caption;
    button.addEventListener('click', listener);
    cell.append(button);
}

async function visitDetails(id) {
    try {
        const response = await fetch('/api/reporting/history/' + id);
        if (!response.ok) throw new Error('Could not load this historical visit.');
        const v = await response.json();
        const details = document.createElement('dl');
        details.className = 'text-left';
        const fields = {
            Visitor: v.fullName, Mobile: v.mobileNumber, Office: v.officeName, Officer: v.officerName,
            Designation: v.designation, Tenure: [v.incumbent, v.tenureStart, v.tenureEnd].filter(Boolean).join(' / '),
            'Police Station': v.policeStation, Purpose: v.purpose, Status: v.status, Decision: v.officerDecision,
            'Rejection reason': v.rejectionReason, Remarks: v.remarks, Outcome: v.visitOutcome,
            'Follow-up': v.followUp, 'Check-in': formatReportDate(v.checkInTime), Checkout: formatReportDate(v.checkOutTime)
        };
        Object.entries(fields).forEach(([label, value]) => {
            const term = document.createElement('dt');
            term.className = 'font-bold mt-2';
            term.textContent = label;
            const description = document.createElement('dd');
            description.textContent = value || '-';
            details.append(term, description);
        });
        await Swal.fire({title: 'Visit Details', html: details, confirmButtonColor: '#0f2a6b'});
    } catch (error) {
        await Swal.fire(uiText('Error'), error.message, 'error');
    }
}

historyForm.addEventListener('submit', event => {
    event.preventDefault();
    historyProfile = null;
    historyFilters = reportParams(historyForm).toString();
    loadHistoryPage(0);
});
reportElement('historyExport').addEventListener('click', downloadHistory);
reportElement('historyPrev').addEventListener('click', () => loadHistoryPage(centralReporting.historyPage - 1));
reportElement('historyNext').addEventListener('click', () => loadHistoryPage(centralReporting.historyPage + 1));

const officeLookup = reportElement('lookupCentralHistory');
const visitPhone = reportElement('vPhone');
visitPhone.addEventListener('input', () => {
    officeLookup.hidden = !centralReporting.options?.mayReadHistory || visitPhone.value.replace(/\D/g, '').length < 10;
});
officeLookup.addEventListener('click', () => {
    historyForm.reset();
    historyForm.elements.mobile.value = visitPhone.value;
    showView('centralHistory');
    historyForm.requestSubmit();
});

let auditRequest = 0;
async function loadAuditPage(page) {
    const token = ++auditRequest;
    const info = reportElement('auditPageInfo');
    try {
        const endpoint = centralReporting.options.superAdmin ? '/api/admin/audit/sessions' : '/api/offices/activity';
        const response = await fetch(endpoint + '?page=' + page);
        if (!response.ok) throw new Error('Could not load audit logs.');
        const events = await response.json();
        if (token !== auditRequest) return;
        const table = reportElement('auditRows');
        table.replaceChildren();
        events.forEach(event => {
            const row = table.insertRow();
            reportCell(row, event.username);
            reportCell(row, event.officerNames || '—').classList.add('whitespace-pre-line');
            reportCell(row, event.officeNames || '—').classList.add('whitespace-pre-line');
            reportCell(row, event.sessionRecord ? formatReportDate(event.loginTime) : 'Session not recorded');
            reportCell(row, event.sessionRecord ? (formatReportDate(event.logoutTime) || 'No sign-out recorded') : '—');
            reportCell(row, event.duration || '—');
            reportCell(row, event.visitorEntries || '—').classList.add('whitespace-pre-line');
        });
        centralReporting.auditPage = page;
        info.textContent = 'Page ' + (page + 1);
        reportElement('auditPrev').disabled = page === 0;
        reportElement('auditNext').disabled = events.length < 50;
    } catch (error) {
        if (token === auditRequest) info.textContent = error.message;
    }
}
reportElement('auditPrev').addEventListener('click', () => loadAuditPage(centralReporting.auditPage - 1));
reportElement('auditNext').addEventListener('click', () => loadAuditPage(centralReporting.auditPage + 1));
