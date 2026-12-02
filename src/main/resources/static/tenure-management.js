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
            const response = await fetch('/api/admin/offices/replacement-candidates');
            if (!response.ok) throw new Error('Could not load officers.');
            const officers = await response.json();
            if (!officers.length) throw new Error('No active officer is available for replacement.');
            const options = Object.fromEntries(officers.map(item => [item.id, item.name.replace(/[&<>"']/g, ' ')]));
            const choice = await Swal.fire({
                title: 'Transfer / Replace Officer',
                text: 'The outgoing tenure will close and unresolved visits will move to the incoming officer.',
                input: 'select', inputOptions: options, inputPlaceholder: 'Select incoming officer',
                showCancelButton: true,
                inputValidator: value => value ? undefined : 'Select an incoming officer.'
            });
            if (!choice.isConfirmed) return;
            const transfer = await fetch('/api/admin/offices/' + officeId + '/transfer', {
                method: 'POST', headers: {'Content-Type': 'application/json'},
                body: JSON.stringify({expectedTenureId: outgoing.id, incomingOfficerId: Number(choice.value)})
            });
            if (!transfer.ok) throw new Error(transfer.status === 409
                ? 'The selected officer has a current tenure or the office changed. Refresh and try again.'
                : 'The transfer could not be completed.');
            const result = await transfer.json();
            message.textContent = 'Replacement saved. Handed-over visits: ' + result.handedOverVisits
                + '. Outgoing accounts removed from this office: ' + result.revokedAccounts + '.';
            await readTenures();
        } catch (error) {
            message.textContent = error.message;
        } finally {
            replace.disabled = !current || office.selectedOptions[0]?.dataset.active !== 'true';
        }
    });

    fetch('/api/admin/offices').then(async response => {
        if (!response.ok) return;
        for (const item of await response.json()) {
            const option = new Option(item.name, item.id);
            option.dataset.active = String(item.active);
            office.add(option);
        }
        panel.hidden = false;
        await readTenures();
    }).catch(error => { message.textContent = error.message; });
})();
