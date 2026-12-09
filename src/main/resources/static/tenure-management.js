(() => {
    const panel = document.getElementById('tenureManagement');
    const office = document.getElementById('tenureOffice');
    const table = document.getElementById('tenureRows');
    const message = document.getElementById('tenureMessage');
    const replace = document.getElementById('replaceOfficer');
    let current;

    async function readTenures() {
        replace.disabled = true;
        current = null;
        table.replaceChildren();
        if (!office.value) return;
        const id = office.value;
        const response = await fetch('/api/admin/offices/' + id + '/tenures');
        if (!response.ok) throw new Error('Could not load officer tenures.');
        const tenures = await response.json();
        if (office.value !== id) return;
        current = tenures.find(tenure => !tenure.endsOn);
        for (const tenure of tenures) {
            const row = table.insertRow();
            const values = [tenure.officerName, tenure.designation, tenure.startsOn, tenure.endsOn || '',
                tenure.endsOn ? 'Previous incumbent' : 'Current incumbent'];
            for (const value of values) {
                const cell = row.insertCell();
                cell.className = 'p-4 text-sm';
                cell.textContent = value;
            }
            const status = row.insertCell();
            status.className = 'p-4 text-sm';
            status.textContent = tenure.officerActive ? 'Active' : 'Inactive';
            if (tenure.endsOn && !tenures.some(item => !item.endsOn && item.officerId === tenure.officerId)) {
                const toggle = document.createElement('button');
                toggle.type = 'button';
                toggle.className = 'ml-3 text-[#25469b] font-bold hover:underline';
                toggle.textContent = tenure.officerActive ? 'Deactivate' : 'Activate';
                toggle.addEventListener('click', async () => {
                    const confirmation = await Swal.fire({
                        title: toggle.textContent + ' ' + tenure.officerName + '?',
                        showCancelButton: true
                    });
                    if (!confirmation.isConfirmed) return;
                    try {
                        const update = await fetch('/api/admin/offices/officers/' + tenure.officerId + '/status', {
                            method: 'PUT', headers: {'Content-Type': 'application/json'},
                            body: JSON.stringify({active: !tenure.officerActive})
                        });
                        if (!update.ok) throw new Error('Could not change officer status. Check for a current tenure.');
                        await readTenures();
                    } catch (error) {
                        message.textContent = error.message;
                    }
                });
                status.appendChild(toggle);
            }
        }
        replace.disabled = !current || office.selectedOptions[0].dataset.active !== 'true';
    }

    office.addEventListener('change', () => {
        message.textContent = '';
        readTenures().catch(error => { message.textContent = error.message; });
    });
    replace.addEventListener('click', async () => {
        const outgoing = current;
        const officeId = office.value;
        replace.disabled = true;
        try {
            const form = document.createElement('div');
            form.className = 'space-y-3 text-left';
            const summary = document.createElement('p');
            summary.textContent = office.selectedOptions[0].text + ' · ' + outgoing.designation
                + '. Unresolved visits will be handed over to the incoming officer.';
            form.append(summary);
            const fields = {};
            for (const [key, caption, type] of [
                ['name', 'Incoming officer full name', 'text'],
                ['serviceCategory', 'Service suffix (IPS / KSPS)', 'text'],
                ['mobile', 'Mobile number', 'tel'],
                ['officePhone', 'Office telephone', 'tel'],
                ['photo', 'Photograph', 'file']
            ]) {
                const label = document.createElement('label');
                label.className = 'block text-sm font-semibold';
                label.textContent = caption;
                const input = document.createElement('input');
                input.type = type;
                input.name = key;
                input.className = 'cyber-input block w-full p-2 rounded-xl';
                if (key === 'photo') input.accept = 'image/jpeg,image/png';
                label.append(input);
                form.append(label);
                fields[key] = input;
            }
            const choice = await Swal.fire({
                title: 'Transfer / Replace Officer',
                html: form,
                showCancelButton: true,
                showLoaderOnConfirm: true,
                allowOutsideClick: () => !Swal.isLoading(),
                confirmButtonText: 'Save replacement',
                preConfirm: async () => {
                    const officer = {expectedTenureId: outgoing.id};
                    for (const key of ['name', 'serviceCategory', 'mobile', 'officePhone']) officer[key] = fields[key].value.trim();
                    if (!officer.name) {
                        Swal.showValidationMessage('Enter the incoming officer’s full name.');
                        return false;
                    }
                    const body = new FormData();
                    body.set('officer', new Blob([JSON.stringify(officer)], {type: 'application/json'}));
                    if (fields.photo.files[0]) body.set('photo', fields.photo.files[0]);
                    try {
                        const response = await fetch('/api/admin/offices/' + officeId + '/transfer/new-officer', {
                            method: 'POST', body
                        });
                        if (response.ok) return await response.json();
                        const reason = response.status === 409
                            ? 'The officer already exists or the tenure changed. Check the officer list and refresh the tenure.'
                            : 'Check the officer details and use a JPEG or PNG under 2 MB.';
                        Swal.showValidationMessage(reason);
                    } catch {
                        Swal.showValidationMessage('Could not reach VMS. Check the current tenure before retrying.');
                    }
                    return false;
                }
            });
            if (!choice.isConfirmed) return;
            const result = choice.value;
            message.textContent = 'Replacement saved. Handed-over visits: ' + result.handedOverVisits
                + '. Outgoing accounts removed from this office: ' + result.revokedAccounts + '.';
            await readTenures();
            await load();
        } catch (error) {
            message.textContent = error.message;
        } finally {
            replace.disabled = !current || office.selectedOptions[0]?.dataset.active !== 'true';
        }
    });

    fetch('/api/admin/offices').then(async response => {
        if (!response.ok) return;
        for (const item of (await response.json()).filter(item => item.active)) {
            const option = new Option(item.name, item.id);
            option.dataset.active = String(item.active);
            office.add(option);
        }
        panel.hidden = false;
        await readTenures();
    }).catch(error => { message.textContent = error.message; });
})();
