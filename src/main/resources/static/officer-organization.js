(() => {
    const byId = id => document.getElementById(id);
    const state = {enabled: false};
    let directory, designations, units, offices, accounts, releaseRoot;
    const referenceLabel = entry => entry.officer
        ? entry.designation + ' – ' + [entry.officer.fullName, entry.officer.service].filter(Boolean).join(', ')
        : entry.designation;

    async function api(path, method = 'GET', body) {
        const multipart = body instanceof FormData;
        const response = await fetch(path, {
            method,
            headers: body && !multipart ? {'Content-Type': 'application/json'} : {},
            body: multipart ? body : body && JSON.stringify(body)
        });
        if (!response.ok) {
            const error = new Error('The request could not be completed (' + response.status + ').');
            error.status = response.status;
            throw error;
        }
        return response.status === 204 ? null : response.json();
    }

    function options(select, entries, placeholder) {
        const previous = select.value;
        select.replaceChildren(new Option(placeholder, ''), ...entries.map(([id, name]) => new Option(name, id)));
        if (Array.from(select.options).some(option => option.value === previous)) select.value = previous;
    }

    async function refresh() {
        [designations, units, offices, accounts] = await Promise.all(
            ['designations', 'units', 'offices', 'users'].map(key => api('/api/admin/' + key)));
        byId('designationOptions').replaceChildren(...[...new Set([
            ...directory.designations, ...designations.map(item => item.name)
        ])].map(name => new Option(name, name)));
        for (const [id, field] of [['departmentOptions', 'department'], ['divisionOptions', 'division']]) {
            byId(id).replaceChildren(...[...new Set(units.map(unit => unit[field]).filter(Boolean))]
                .sort().map(name => new Option(name, name)));
        }
        const rootId = offices.find(item => item.code === releaseRoot?.referenceId)?.unitId;
        const inRelease = office => {
            for (let unit = units.find(item => item.id === office.unitId); unit;
                 unit = units.find(item => item.id === unit.parentId)) {
                if (unit.id === rootId) return true;
            }
            return !releaseRoot;
        };
        const choices = offices.filter(item => item.active && inRelease(item));
        byId('referenceOfficerChoices').replaceChildren(...directory.units.filter(unit =>
            !offices.some(office => office.code === unit.referenceId && !office.active)).map(unit => new Option(referenceLabel(unit))));
        options(byId('profileOffice'), [...(releaseRoot ? [] : [['new', '+ Add New Office']]),
            ...choices.map(item => [item.id, item.name])], 'Save profile without assignment');
        options(byId('profileParent'), units.filter(item => item.active).map(item => [item.id, item.name]), 'No parent selected');
    }



    async function prefill() {
        const input = byId('referenceOfficer').value;
        const entry = directory.units.find(unit => referenceLabel(unit) === input);
        if (!entry) return;
        const officer = entry.officer;
        const sameName = officers.filter(item => officer && normalizedName(item.name) === normalizedName(officer.fullName));
        if (sameName.length === 1) {
            editOfficer(sameName[0].id);
            await state.pendingEdit;
            byId('referenceOfficer').value = input;
        } else if (editingOfficerId !== null) {
            resetOfficerForm();
            byId('referenceOfficer').value = input;
            byId('officerMode').value = 'directory';
            byId('referenceFields').hidden = false;
        }
        byId('name').value = officer?.fullName || '';
        byId('dept').value = directory.organization;
        byId('mobileNumber').value = officer?.mobile || '';
        byId('officialDesignation').value = entry.designation;
        byId('serviceCategory').value = officer?.service || '';
        byId('officerDivision').value = entry.division || '';
        byId('officePhone').value = officer?.officePhone || '';
        byId('suggestedOffice').value = entry.officeName;
        const parent = directory.units.find(unit => unit.referenceId === entry.parentReferenceId);
        byId('profileParent').value = units.find(unit => unit.name === parent?.officeName)?.id || '';
        byId('referenceNotes').textContent = [
            'Supplied snapshot ' + directory.sourceUpdatedOn,
            parent && 'Suggested reporting authority: ' + parent.officeName,
            ...entry.warnings
        ].filter(Boolean).join('. ');
        const configured = offices.find(item => item.code === entry.referenceId && item.active);
        byId('profileOffice').value = configured ? String(configured.id) : '';
        byId('suggestedOfficeLabel').hidden = Boolean(releaseRoot);
        if (sameName.length === 1) byId('referenceNotes').textContent += ' · Editing the existing profile.';
    }

    function today() {
        const parts = new Intl.DateTimeFormat('en-CA', {timeZone: 'Asia/Kolkata',
            year: 'numeric', month: '2-digit', day: '2-digit'}).formatToParts();
        return ['year', 'month', 'day'].map(key => parts.find(part => part.type === key).value).join('-');
    }

    async function designation(name) {
        if (!name) return null;
        return designations.find(item => item.name.toLowerCase() === name.toLowerCase())
            || await api('/api/admin/designations', 'POST', {name});
    }

    const normalizedName = value => value.trim().replace(/\s+/g, ' ').toLowerCase();

    state.validate = async (name, id) => {
        await state.pendingEdit;
        if (id == null && officers.some(item => normalizedName(item.name) === normalizedName(name))) {
            throw new Error('An officer with this name already exists. Use Edit, or select the existing officer in Officers and Tenures.');
        }
        const office = byId('profileOffice').value;
        if (!office) return;
        if (!byId('officialDesignation').value.trim()) throw new Error('Enter a designation before assigning an office.');
        if (office === 'new') return;
        const current = (await api('/api/admin/offices/' + office + '/tenures')).find(item => !item.endsOn);
        if (current && current.officerId !== id) {
            throw new Error('This office already has an incumbent. Save without an assignment, then use Transfer / Replace Officer.');
        }
    };

    state.save = async id => {
        const role = await designation(byId('officialDesignation').value.trim());
        const division = byId('officerDivision').value.trim() || releaseRoot?.division || '';
        const serviceCategory = byId('serviceCategory').value.trim();
        await api('/api/admin/officer-profiles/' + id, 'PUT', {
            designationId: role?.id || null, serviceCategory, division, officePhone: byId('officePhone').value
        });
        const photo = byId('officerPhoto').files[0];
        if (photo) {
            const payload = new FormData();
            payload.append('photo', photo);
            await api('/api/admin/offices/officers/' + id + '/portrait', 'PUT', payload);
            byId('officerPhoto').value = '';
        }

        let office = byId('profileOffice').value;
        if (office) {
            if (!role) throw new Error('Enter a designation before assigning an office.');
            if (office === 'new') {
                const name = byId('suggestedOffice').value.trim();
                if (!name) throw new Error('Enter the new office name.');
                const code = 'OFF-' + crypto.randomUUID();
                office = (await api('/api/admin/offices', 'POST', {
                    name, code, division, department: byId('dept').value,
                    parentId: Number(byId('profileParent').value) || null
                })).id;
                await refresh();
                byId('profileOffice').value = office;
            }
            const current = (await api('/api/admin/offices/' + office + '/tenures')).find(item => !item.endsOn);
            if (current?.officerId !== id) {
                await api('/api/admin/offices/' + office + '/incumbent', 'POST', {
                    officerId: id, designationCode: role.code, startsOn: today(), serviceCategory
                });
            }
        }
        await refresh();
    };

    state.reset = () => {
        for (const id of ['officialDesignation', 'serviceCategory', 'officerDivision', 'officePhone', 'officerPhoto',
            'profileOffice', 'profileParent', 'suggestedOffice', 'referenceOfficer']) byId(id).value = '';
        byId('suggestedOfficeLabel').hidden = true;
        byId('profileParentLabel').hidden = true;
        byId('referenceNotes').textContent = '';
        if (releaseRoot) byId('officerDivision').value = releaseRoot.division || '';
    };

    state.edit = async id => {
        if (!state.enabled) return;
        state.reset();
        try {
            const profile = await api('/api/admin/officer-profiles/' + id);
            if (editingOfficerId !== id) return;
            byId('officialDesignation').value = designations.find(item => item.id === profile.designationId)?.name || '';
            byId('serviceCategory').value = profile.serviceCategory || '';
            byId('officerDivision').value = profile.division || '';
            byId('officePhone').value = profile.officePhone || '';
        } catch (error) {
            Swal.fire('Officer details unavailable', error.message, 'error');
        }
    };

    const choices = entries => entries.map(item => [item.id, item.name || item.username]);
    const optionField = (key, title, entries) => [key, title, 'select', entries];
    const textField = (key, title, type = 'text', value = '') => [key, title, type, value];

    async function form(title, fields, submit) {
        const root = document.createElement('div');
        root.className = 'space-y-3 text-left';
        const controls = {};
        for (const [key, label, type, setting] of fields) {
            const wrapper = document.createElement('label');
            wrapper.className = 'block text-sm font-semibold';
            wrapper.textContent = label;
            const control = document.createElement(type === 'select' ? 'select' : 'input');
            control.className = 'cyber-input block w-full p-2 rounded-xl';
            if (type === 'select') options(control, setting, 'Select');
            else {
                control.type = type;
                if (type === 'checkbox') control.checked = Boolean(setting);
                else control.value = setting;
            }
            controls[key] = control;
            wrapper.append(control);
            root.append(wrapper);
        }
        return Swal.fire({
            title, html: root, showCancelButton: true, confirmButtonColor: '#25469b',
            preConfirm: async () => {
                try {
                    const values = Object.fromEntries(Object.entries(controls).map(([key, control]) =>
                        [key, control.type === 'checkbox' ? control.checked : control.value]));
                    return await submit(values) || true;
                } catch (error) {
                    Swal.showValidationMessage(error.message);
                    return false;
                }
            }
        });
    }

    async function configure() {
        await refresh();
        const selection = await Swal.fire({
            title: releaseRoot ? 'Office Setup' : 'Advanced Setup', input: 'select', inputOptions: releaseRoot ? {
                office: 'Add or edit office', status: 'Enable or pause office', station: 'Assign police station',
                unmap: 'Remove police station mapping', code: 'Set office registration code',
                tenure: 'Assign officer', permission: 'Grant or revoke office permissions'
            } : {
                unit: 'Add or edit organizational unit', office: 'Add or edit office', station: 'Assign police station',
                tenure: 'Assign officer or additional charge', close: 'End an officer assignment', user: 'Create or update login account',
                membership: 'Assign or end staff membership', permission: 'Grant or revoke reporting access',
                notification: 'Configure WhatsApp recipient', status: 'Enable or pause office',
                unmap: 'Remove police station mapping', code: 'Set office registration code'
            }, showCancelButton: true, confirmButtonColor: '#25469b'
        });
        if (!selection.isConfirmed) return;
        const office = optionField('office', 'Office', choices(offices));
        const user = optionField('user', 'User account', choices(accounts));
        const active = textField('active', 'Active', 'checkbox', true);
        switch (selection.value) {
            case 'unit':
                await form('Organizational unit', [
                    optionField('id', 'Existing unit (leave empty to add)', choices(units)),
                    textField('name', 'Unit name'), textField('department', 'Department'), textField('division', 'Division'),
                    optionField('parent', 'Reporting authority', choices(units)), active,
                    textField('divisionRoot', 'Show as a reporting division', 'checkbox')
                ], ({id, name, department, division, parent, active, divisionRoot}) => api('/api/admin/units' + (id ? '/' + id : ''),
                    id ? 'PUT' : 'POST', {name, department, division, parentId: Number(parent) || null, active, divisionRoot}));
                break;
            case 'office':
                await form('Office', [optionField('id', 'Existing office (leave empty to add)', choices(offices)),
                    textField('name', 'Office name'), textField('code', 'Code for new office'), active,
                    optionField('unitId', 'Organizational unit', choices(units))
                ], ({id, ...values}) => api('/api/admin/offices' + (id ? '/' + id : ''), id ? 'PUT' : 'POST', {
                    ...values, unitId: Number(values.unitId) || null,
                    parentId: offices.find(item => item.code === releaseRoot?.referenceId)?.unitId || null,
                    division: releaseRoot?.division || null
                }));
                break;
            case 'status':
                await form('Office availability', [office, active], ({office, active}) => {
                    const selected = offices.find(item => String(item.id) === office);
                    if (!selected) throw new Error('Select an office.');
                    return api('/api/admin/offices/' + office, 'PUT', {name: selected.name, active});
                });
                break;
            case 'code':
                await form('Set office registration code', [office, textField('code', 'New registration code (12–128 characters)', 'password')],
                    ({office, code}) => api('/api/admin/offices/' + office + '/signup-code', 'PUT', {code}));
                break;
            case 'unmap': {
                const selected = await Swal.fire({title: 'Select office', input: 'select',
                    inputOptions: Object.fromEntries(choices(offices.filter(item => item.active))), showCancelButton: true});
                if (!selected.isConfirmed || !selected.value) break;
                const path = '/api/admin/offices/' + selected.value + '/stations';
                const stations = await api(path);
                if (!stations.length) {
                    await Swal.fire('No station mappings');
                    break;
                }
                await form('Remove station mapping', [optionField('station', 'Police station',
                    stations.map(item => [item.code, item.name]))], ({station}) => {
                    if (!station) throw new Error('Select a station.');
                    return api(path + '/' + encodeURIComponent(station), 'DELETE');
                });
                break;
            }
            case 'station':
                await form('Assign police station', [office, textField('code', 'Station code'),
                    textField('name', 'Station name'), textField('nameKn', 'Station name in Kannada')
                ], ({office, ...body}) => api('/api/admin/offices/' + office + '/stations', 'POST', {
                    ...body, nameKn: body.nameKn.trim() || null
                }));
                break;
            case 'tenure':
                await form('Assign officer', [office, optionField('officerId', 'Officer', choices(officers)),
                    optionField('designationCode', 'Designation', designations.map(entry => [entry.code, entry.name])),
                    optionField('assignmentType', 'Assignment type',
                        [['PRIMARY', 'Primary'], ['ACTING', 'Acting'], ['ADDITIONAL_CHARGE', 'Additional charge']]),
                    textField('startsOn', 'Start date', 'date', today())
                ], ({office, ...body}) => api('/api/admin/offices/' + office + '/incumbent', 'POST', {
                    ...body, officerId: Number(body.officerId), assignmentType: body.assignmentType || 'PRIMARY'
                }));
                break;
            case 'close': {
                const selected = await Swal.fire({title: 'End officer assignment', input: 'select',
                    inputOptions: Object.fromEntries(choices(offices)), showCancelButton: true});
                if (!selected.isConfirmed || !selected.value) break;
                const path = '/api/admin/offices/' + selected.value + '/tenures';
                const current = (await api(path)).find(item => !item.endsOn);
                if (!current) {
                    await Swal.fire('No current assignment');
                    break;
                }
                const confirmation = await Swal.fire({title: 'End ' + current.officerName + '’s assignment?',
                    showCancelButton: true, confirmButtonColor: '#25469b'});
                if (confirmation.isConfirmed) await api(path + '/' + current.id + '/close', 'PUT');
                break;
            }
            case 'user':
                await form('User account', [user, textField('username', 'Username for new account'),
                    textField('fullName', 'Full name'), textField('password', 'New password', 'password'),
                    optionField('role', 'Role', ['RECEPTIONIST', 'OFFICER', 'ADMIN', 'SUPER_ADMIN'].map(role => [role, role])),
                    textField('active', 'Activate account', 'checkbox', false)
                ], ({user, ...body}) => api('/api/admin/users' + (user ? '/' + user : ''), user ? 'PUT' : 'POST', body));
                break;
            case 'membership':
                await form('Office membership', [office, user,
                    optionField('officerId', 'Officer identity (leave empty for staff)', choices(officers)),
                    textField('startsOn', 'Start date', 'date', today()), textField('endsOn', 'End date', 'date')
                ], ({office, user, officerId, startsOn, endsOn}) => api('/api/admin/offices/' + office + '/users/' + user, 'PUT',
                    {officerId: Number(officerId) || null, startsOn: startsOn || null, endsOn: endsOn || null}));
                break;
            case 'permission':
                await form('Office permission', [office, user,
                    optionField('operation', 'Permission', ['REPORT', 'HISTORY', 'EXPORT_HISTORY', 'OFFICE_ACTIVITY'].map(item => [item, item])),
                    textField('includeDescendants', 'Include subordinate offices', 'checkbox'),
                    optionField('requiredRole', 'Require a role', ['RECEPTIONIST', 'OFFICER', 'ADMIN'].map(item => [item, item])),
                    optionField('requiredDesignationId', 'Require a designation', choices(designations)),
                    textField('revoke', 'Revoke this grant', 'checkbox')
                ], ({user, office, revoke, ...body}) => api('/api/admin/users/' + user + '/permissions', revoke ? 'DELETE' : 'PUT',
                    {...body, requiredRole: body.requiredRole || null, requiredDesignationId: Number(body.requiredDesignationId) || null,
                        officeId: Number(office)}));
                break;
            case 'notification':
                await form('Office WhatsApp configuration', [office, textField('recipient', 'Approved WhatsApp recipient'),
                    textField('templateSid', 'Twilio content template SID (optional)'),
                    textField('verified', 'I verified this recipient', 'checkbox')
                ], ({office, ...body}) => api('/api/admin/offices/' + office + '/notification', 'PUT', body));
                break;
        }
        await refresh();
    }

    window.officerOrganization = state;

    async function updateAdminBanner() {
        const response = await fetch('/api/offices/banner');
        if (!response.ok) return;
        const scope = await response.json();
        const profile = document.querySelector('.masthead-profile');
        const name = profile.querySelector('.masthead-profile-name');
        const [designation, office] = profile.querySelector('.masthead-profile-role').children;
        for (const label of [name, designation, office]) delete label.dataset.i18n;
        name.textContent = [scope.officerName, scope.serviceCategory].filter(Boolean).join(' ');
        designation.textContent = scope.designation;
        office.textContent = [scope.officeName, scope.division].filter(Boolean).join(' / ');
        const portrait = profile.querySelector('.masthead-portrait');
        portrait.setAttribute('aria-label', scope.portraitAvailable ? scope.officerName : 'Default Commissioner portrait');
        if (scope.portraitAvailable) {
            portrait.style.background = 'url("/api/offices/banner/portrait") center / cover no-repeat';
        } else {
            portrait.style.removeProperty('background');
        }
    }

    async function init() {
        try {
            const [snapshot, scope] = await Promise.all([
                api('/api/admin/officer-directory'), api('/api/admin/officer-directory/scope')
            ]);
            directory = snapshot;
            await updateAdminBanner();
            releaseRoot = directory.units.find(unit => unit.referenceId === scope.referenceRoot);
            await refresh();
            state.enabled = true;
            byId('directoryControls').hidden = false;
            byId('officerDetails').hidden = false;
            byId('configureOrganization').hidden = false;
            if (releaseRoot) byId('configureOrganization').textContent = 'Office Setup';
            if (releaseRoot) {
                for (const id of ['eid', 'dept', 'serviceCategory']) byId(id).closest('div, label').hidden = true;
                byId('officerDivisionLabel').hidden = true;
                byId('officerDivision').value = releaseRoot.division || '';
            }
            byId('officerMode').onchange = event => {
                const manual = event.target.value === 'manual';
                if (manual) resetOfficerForm();
                byId('referenceFields').hidden = manual;
            };
            byId('referenceOfficer').onchange = () => prefill().catch(error =>
                Swal.fire('Officer details unavailable', error.message, 'error'));
            byId('profileOffice').onchange = event => {
                byId('suggestedOfficeLabel').hidden = event.target.value !== 'new';
                byId('profileParentLabel').hidden = event.target.value !== 'new';
            };
            byId('addDesignation').onclick = async () => {
                const result = await form('Add New Designation', [textField('name', 'Designation')], ({name}) => designation(name.trim()));
                if (result.isConfirmed && result.value?.name) byId('officialDesignation').value = result.value.name;
                await refresh();
            };
            byId('configureOrganization').onclick = () => configure().catch(error =>
                Swal.fire('Configuration unavailable', error.message, 'error'));
        } catch (error) {
            if (![401, 403, 404].includes(error.status)) console.error(error);
        }
    }

    init();
})();
