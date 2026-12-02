const centralReporting = {enabled: false, options: null, filters: '', historyPage: 0, auditPage: 0};
const reportElement = id => document.getElementById(id);

async function initializeCentralReporting() {
    try {
        const response = await fetch('/api/reporting/options');
        if (!response.ok) return;
        centralReporting.options = await response.json();
        centralReporting.enabled = true;
        const options = centralReporting.options;
        reportElement('centralFilters').hidden = false;
        reportElement('centralOfficeFilter').hidden = !options.superAdmin;
        reportElement('centralTenureFilter').hidden = !options.superAdmin;
        reportElement('historyOfficeFilter').hidden = !options.superAdmin;
        reportElement('navCentralHistory').hidden = !options.mayReadHistory;
        reportElement('navAuditLogs').hidden = !options.superAdmin;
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
            const select = form.elements.office;
            select.add(new Option('All Offices', 'ALL'));
            select.add(new Option('Commissioner of Police', 'COMMISSIONER'));
            select.add(new Option('All DCPs', 'DCP'));
            options.offices.forEach(({id, name, officerName}) =>
                select.add(new Option(officerName ? name + ' / ' + officerName : name, String(id))));
        }
        if (location.pathname === '/centralized-visitor-history' && options.mayReadHistory) showView('centralHistory');
        if (location.pathname === '/audit-logs' && options.superAdmin) showView('auditLogs');
    } catch (error) {
        console.error('Could not load reporting options', error);
    }
}

function reportParams(form) {
    const params = new URLSearchParams();
    for (const [key, value] of new FormData(form)) {
        if (!value.trim()) continue;
        if (key === 'office') {
            params.set(/^\d+$/.test(value) ? 'officeId' : 'officeType', value);
        } else {
            params.set(key, value);
        }
    }
    return params;
}

function dashboardReportParams() {
    return centralReporting.filters;
}

let centralDashboardRequest = 0;
async function refreshCentralDashboard() {
    const id = ++centralDashboardRequest;
    const response = await fetch('/api/reporting/dashboard?' + dashboardReportParams());
    if (!response.ok) throw new Error('Could not load the selected dashboard metrics.');
    const {totals, hourly, purposes, recent} = await response.json();
    if (id !== centralDashboardRequest) return;
    reportElement('statToday').textContent = totals.today;
    reportElement('statInside').textContent = totals.inside;
    reportElement('statExits').textContent = totals.todayExits;
    reportElement('statPending').textContent = totals.pending;
    reportElement('centralMetricSummary').textContent = [
        ['Total visits', totals.visits], ['Approved', totals.approved], ['Rejected', totals.rejected],
        ['Checked in', totals.checkedIn], ['Checked out', totals.checkedOut], ['Repeat visits', totals.repeatVisits]
    ].map(([label, value]) => uiText(label) + ': ' + value).join(' | ');
    renderTrend([], hourly);
    renderPurposeChart([], purposes);
    renderRecentVisitors(recent);
}

reportElement('centralFilterForm').addEventListener('submit', event => {
    event.preventDefault();
    centralReporting.filters = reportParams(event.currentTarget).toString();
    refreshCentralDashboard().catch(error => { reportElement('centralMetricSummary').textContent = error.message; });
});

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

function downloadHistory() {
    const params = new URLSearchParams(historyFilters);
    if (historyProfile) params.set('profileId', historyProfile);
    window.location.href = '/api/reporting/history/export?' + params;
}

async function loadHistoryPage(page) {
    const token = ++historyRequest;
    const summary = reportElement('historySummary');
    const table = reportElement('centralHistoryRows');
    const params = new URLSearchParams(historyFilters);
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
                'Commissioner: ' + profile.commissionerVisits, 'DCP: ' + profile.dcpVisits,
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
        const response = await fetch('/api/admin/audit?page=' + page);
        if (!response.ok) throw new Error('Could not load audit logs.');
        const events = await response.json();
        if (token !== auditRequest) return;
        const table = reportElement('auditRows');
        table.replaceChildren();
        events.forEach(event => {
            const row = table.insertRow();
            [formatReportDate(event.occurredAt), event.actorUserId || event.actorType, event.action, event.officeId,
                [event.recordType, event.recordId].filter(Boolean).join(' '),
                [event.authorizationReference, event.scopeSummary].filter(Boolean).join(' | ')]
                .forEach(value => reportCell(row, value));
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


const grantForm = reportElement('historyGrantForm');
const grantMessage = reportElement('grantMessage');
let grantSequence = 0;

async function loadGrantUsers() {
    const previous = grantForm.elements.userId.value;
    try {
        const response = await fetch('/api/admin/history-grants/eligible-users');
        if (!response.ok) throw new Error('Could not load eligible staff accounts.');
        const users = await response.json();
        grantForm.elements.userId.replaceChildren(new Option('Select staff account', ''));
        users.forEach(user => {
            grantForm.elements.userId.add(new Option(user.name + ' / ' + (user.officeName || user.role), user.id));
        });
        grantForm.elements.userId.value = previous;
        grantForm.elements.officeId.replaceChildren(new Option('All authorized offices', ''));
        centralReporting.options.offices.forEach(item => grantForm.elements.officeId.add(new Option(item.name, item.id)));
        await loadStaffGrants();
    } catch (error) { grantMessage.textContent = error.message; }
}

async function loadStaffGrants() {
    const seq = ++grantSequence;
    const list = reportElement('grantHistory');
    const user = grantForm.elements.userId.value;
    list.replaceChildren();
    if (!user) return;
    const response = await fetch('/api/admin/history-grants?userId=' + encodeURIComponent(user));
    if (!response.ok) throw new Error('Could not load grants for this account.');
    const grants = await response.json();
    if (seq !== grantSequence) return;
    grants.forEach(grant => {
        const item = document.createElement('li');
        item.className = 'py-2 flex items-center flex-wrap gap-3 text-sm';
        const office = centralReporting.options.offices.find(option => option.id === grant.officeId);
        const label = document.createElement('span');
        const expired = grant.expiresAt && new Date(grant.expiresAt) <= new Date();
        label.textContent = [grant.permission, office?.name || 'All authorized offices', grant.authorizationReference,
            grant.revokedAt ? 'Revoked' : expired ? 'Expired' : 'Active'].join(' | ');
        item.append(label);
        if (!grant.revokedAt && !expired) {
            addReportButton(item, 'Revoke', async () => {
                const confirm = await Swal.fire({title: 'Revoke this access grant?', showCancelButton: true});
                if (!confirm.isConfirmed) return;
                try {
                    const update = await fetch('/api/admin/history-grants/' + grant.id, {method: 'DELETE'});
                    if (!update.ok) throw new Error('Could not revoke access.');
                    await Promise.all([loadStaffGrants(), loadAuditPage(0)]);
                } catch (error) { grantMessage.textContent = error.message; }
            });
        }
        list.append(item);
    });
}

grantForm.elements.userId.addEventListener('change', () => {
    grantMessage.textContent = '';
    loadStaffGrants().catch(error => { grantMessage.textContent = error.message; });
});
grantForm.addEventListener('submit', async event => {
    event.preventDefault();
    const fields = grantForm.elements;
    try {
        const body = {
            userId: Number(fields.userId.value),
            officeId: fields.officeId.value ? Number(fields.officeId.value) : null,
            permission: fields.permission.value,
            authorizationReference: fields.authorizationReference.value.trim(),
            expiresAt: fields.expiresAt.value ? new Date(fields.expiresAt.value).toISOString() : null
        };
        const response = await fetch('/api/admin/history-grants', {
            method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(body)
        });
        if (!response.ok) throw new Error('Could not save grant. Check the account, reference, and expiry.');
        grantMessage.textContent = 'Access grant saved.';
        fields.authorizationReference.value = '';
        await Promise.all([loadStaffGrants(), loadAuditPage(0)]);
    } catch (error) { grantMessage.textContent = error.message; }
});
