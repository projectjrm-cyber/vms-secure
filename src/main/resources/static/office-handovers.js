(() => {
    const panel = document.getElementById('officeHandovers');
    const table = document.getElementById('handoverRows');

    async function loadHandovers() {
        const response = await officeFetch('/api/visitors/handovers');
        if (!response.ok) {
            panel.hidden = true;
            return;
        }

        const {entries, mayDecide} = await response.json();
        panel.hidden = entries.length === 0;
        table.replaceChildren();
        for (const entry of entries) {
            const row = table.insertRow();
            for (const value of [entry.fullName, entry.purpose, entry.policeStation, entry.status]) {
                const cell = row.insertCell();
                cell.className = 'p-4 text-sm';
                cell.textContent = value || '';
            }
            const actions = row.insertCell();
            actions.className = 'p-4 flex flex-wrap gap-2';
            if (mayDecide && entry.status === 'PENDING') {
                addAction(actions, 'Approve', '/api/visitors/' + entry.id + '/decision', 'APPROVED');
                addAction(actions, 'Reject', '/api/visitors/' + entry.id + '/decision', 'REJECTED');
            }
            addAction(actions, 'Check Out', '/api/visitors/handovers/' + entry.id + '/checkout');
        }
        applyDashboardLanguage(panel);
    }

    function addAction(cell, label, path, status) {
        const button = document.createElement('button');
        button.type = 'button';
        button.className = 'recent-checkout';
        button.dataset.i18n = label;
        button.textContent = label;
        button.addEventListener('click', async () => {
            const result = await Swal.fire({title: uiText(label), showCancelButton: true});
            if (!result.isConfirmed) return;
            button.disabled = true;
            try {
                const options = status
                    ? {method: 'PUT', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({status})}
                    : {method: 'PUT'};
                const update = await officeFetch(path, options);
                if (!update.ok) throw new Error();
                await loadHandovers();
            } catch {
                await Swal.fire(uiText('Error'), uiText('Could not update visitor.'), 'error');
            } finally {
                button.disabled = false;
            }
        });
        cell.appendChild(button);
    }

    window.addEventListener('load', () => {
        loadHandovers().catch(console.error);
        setInterval(() => loadHandovers().catch(console.error), 10000);
    });
})();
