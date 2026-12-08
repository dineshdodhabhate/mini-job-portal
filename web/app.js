'use strict';

const jobsList = document.getElementById('jobs');
const listingStatus = document.getElementById('listing-status');
const search = document.getElementById('search');
const postedFilter = document.getElementById('posted-filter');
const section = document.getElementById('application');
const title = document.getElementById('application-title');
const form = document.getElementById('apply');
const result = document.getElementById('result');
const submit = form.querySelector('button');
const accountSection = document.getElementById('account');
const authForm = document.getElementById('auth-form');
const authMessage = document.getElementById('auth-message');
const verifyForm = document.getElementById('verify-form');
const adminPanel = document.getElementById('admin-panel');
const jobForm = document.getElementById('job-form');
const jobMessage = document.getElementById('job-message');
let session = { role: '', email: '', needsAdmin: false, verifyEmail: false };
let authMode = 'login';
let sessionReady = false;
const resetForm = document.getElementById('reset-form');
let jobs = [];
let lastSnapshot = '';
let saving = false;
const dateFormat = new Intl.DateTimeFormat('en-IN', {
    day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC'
});

function formatDate(date) {
    return dateFormat.format(new Date(date + 'T00:00:00Z'));
}

function matchesDate(job) {
    const range = postedFilter.value;
    if (range === 'all') return true;
    if (range === 'month') return job.withinMonth;
    return job.daysAgo <= Number(range);
}

function syncFormStatus() {
    if (section.hidden) return;
    const selected = jobs.find(job => job.id === form.elements.jobId.value);
    submit.disabled = saving || !selected?.open || session.role !== 'applicant' || session.verifyEmail;
    if (!saving && !selected?.open) result.textContent = 'Applications are closed for this role.';
}

function node(tag, text, cssClass) {
    const element = document.createElement(tag);
    element.textContent = text;
    if (cssClass) element.className = cssClass;
    return element;
}

function showApplication(job) {
    if (!sessionReady || session.role === 'admin' || saving || !job.open) return;
    if (session.role !== 'applicant' || session.verifyEmail) {
        accountSection.hidden = false;
        accountSection.scrollIntoView();
        authMessage.textContent = session.verifyEmail
            ? 'Verify your registered email before applying.'
            : 'Sign in with an applicant account to apply in Mini Job Portal.';
        return;
    }
    form.reset();
    form.elements.jobId.value = job.id;
    document.getElementById('applicant-email').value = session.email;
    title.textContent = 'Apply: ' + job.title;
    result.textContent = '';
    section.hidden = false;
    syncFormStatus();
    title.focus();
}

function renderJobs() {
    const query = search.value.trim().toLowerCase();
    const matches = jobs.filter(job => matchesDate(job) &&
        [job.title, job.company, job.location, job.skills, job.type]
            .some(value => value.toLowerCase().includes(query)))
        .sort((a, b) => a.daysAgo - b.daysAgo);
    listingStatus.textContent = matches.length
        ? matches.length + (matches.length === 1 ? ' role' : ' roles')
        : 'No roles match your search and date filter.';
    const expanded = new Set([...jobsList.querySelectorAll('details[open]')].map(item => item.dataset.jobId));
    jobsList.replaceChildren();
    for (const job of matches) {
        const card = node('article', '', 'card');
        const details = node('details', '');
        details.dataset.jobId = job.id;
        details.open = expanded.has(job.id);
        details.append(node('summary', 'View details'), node('p', job.description),
            node('p', 'Skills: ' + job.skills));
        let apply;
        if (sessionReady && session.role !== 'admin') {
            if (job.open && job.applyUrl) {
                apply = node('a', 'Apply on ' + job.source, 'apply-link');
                apply.href = job.applyUrl;
                apply.target = '_blank';
                apply.rel = 'noopener noreferrer';
            } else {
                apply = node('button', job.open ? 'Apply' : 'Applications closed');
                apply.type = 'button';
                apply.disabled = !job.open;
                apply.setAttribute('aria-label', job.open ? 'Apply for ' + job.title : 'Applications closed for ' + job.title);
                apply.addEventListener('click', () => showApplication(job));
            }
        }
        const age = job.daysAgo === 0 ? 'today' : job.daysAgo + (job.daysAgo === 1 ? ' day ago' : ' days ago');
        const status = job.applyUrl && job.open ? 'Check on ' + job.source : (job.open ? 'Open' : 'Closed');
        card.append(node('p', job.type, 'tag'), node('h3', job.title),
            node('p', job.company + ' · ' + job.location),
            node('p', status, job.open ? 'badge open' : 'badge closed'),
            node('p', 'Posted: ' + formatDate(job.postedOn) + ' (' + age + ')', 'date'),
            node('p', 'Last date to apply: ' + formatDate(job.closesOn), 'date'),
            details);
        if (apply) card.append(apply);
        if (job.applyUrl) card.append(node('p', 'Applications and employer status are handled on the source site.', 'date'));
        jobsList.append(card);
    }
}

async function loadJobs() {
    try {
        const response = await fetch('/api/jobs');
        if (!response.ok) throw new Error();
        const latestJobs = await response.json();
        const snapshot = JSON.stringify(latestJobs);
        if (snapshot !== lastSnapshot) {
            jobs = latestJobs;
            lastSnapshot = snapshot;
            renderJobs();
            syncFormStatus();
        }
    } catch {
        listingStatus.textContent = lastSnapshot
            ? 'Could not refresh status. Showing the last available results.'
            : 'Could not load jobs. Start the Java server and reload.';
        lastSnapshot = '';
    }
}


async function post(path, fields) {
    const response = await fetch(path, { method: 'POST', headers: {'X-FirstRole': '1'}, body: new URLSearchParams(fields) });
    return {ok: response.ok, message: await response.text()};
}

function setAuthMode(mode) {
    authMode = mode;
    document.getElementById('reset-link').hidden = Boolean(session.role) || mode !== 'login';
    authForm.reset();
    const label = mode === 'register' ? 'Register' : mode === 'setup-admin' ? 'Create admin account' : 'Sign in';
    document.getElementById('auth-heading').textContent = label;
    document.getElementById('auth-submit').textContent = label;
    document.getElementById('password-help').hidden = mode === 'login';
    authForm.elements.password.minLength = mode === 'login' ? 0 : 8;
    authForm.elements.password.autocomplete = mode === 'login' ? 'current-password' : 'new-password';
    const setup = mode === 'setup-admin';
    document.getElementById('setup-field').hidden = !setup;
    authForm.elements.adminCode.disabled = !setup;
    authForm.elements.adminCode.required = setup;
}

async function loadSession() {
    const response = await fetch('/api/session');
    if (!response.ok) throw new Error('Session unavailable.');
    session = await response.json();
    sessionReady = true;
    renderJobs();
    document.getElementById('auth-actions').hidden = Boolean(session.role) || !resetForm.hidden;
    authForm.hidden = Boolean(session.role) || !resetForm.hidden;
    document.getElementById('reset-link').hidden = Boolean(session.role) || !resetForm.hidden || authMode !== 'login';
    document.getElementById('choose-admin').hidden = !session.needsAdmin;
    document.getElementById('identity').hidden = !session.role;
    document.getElementById('identity').textContent = session.email;
    document.getElementById('auth-link').hidden = Boolean(session.role) && !session.verifyEmail;
    document.getElementById('logout-button').hidden = !session.role;
    verifyForm.hidden = !session.verifyEmail;
    adminPanel.hidden = session.role !== 'admin';
    if (session.role !== 'applicant') { section.hidden = true; form.reset(); }
    if (session.role === 'admin') await loadApplications();
}

async function handleAction(control, status, task) {
    control.disabled = true;
    try { await task(); }
    catch { status.textContent = 'Could not reach Mini Job Portal. Try again.'; }
    finally { control.disabled = false; }
}

for (const [id, mode] of [['choose-login','login'],['choose-register','register'],['choose-admin','setup-admin']]) {
    document.getElementById(id).addEventListener('click', () => { authMessage.textContent = ''; setAuthMode(mode); });
}


function toggleResetFields(ready) {
    document.getElementById('reset-fields').hidden = !ready;
    document.getElementById('finish-reset').hidden = !ready;
    for (const name of ['code', 'password', 'confirm']) resetForm.elements[name].disabled = !ready;
    document.getElementById('request-reset').textContent = ready ? 'Send another code' : 'Send reset code';
}

function leavePasswordReset() {
    resetForm.reset();
    resetForm.hidden = true;
    toggleResetFields(false);
    document.getElementById('reset-message').textContent = '';
    authForm.hidden = false;
    document.getElementById('auth-actions').hidden = false;
    setAuthMode('login');
    authForm.elements.email.focus();
}

document.getElementById('forgot-password').addEventListener('click', () => {
    const email = authForm.elements.email.value;
    resetForm.reset();
    toggleResetFields(false);
    resetForm.elements.email.value = email;
    resetForm.hidden = false;
    authForm.hidden = true;
    document.getElementById('auth-actions').hidden = true;
    document.getElementById('reset-link').hidden = true;
    authMessage.textContent = '';
    resetForm.elements.email.focus();
});
document.getElementById('cancel-reset').addEventListener('click', leavePasswordReset);

resetForm.addEventListener('submit', async event => {
    event.preventDefault();
    const request = document.getElementById('request-reset');
    const finish = document.getElementById('finish-reset');
    const message = document.getElementById('reset-message');
    const confirm = document.getElementById('cancel-reset');
    const isFinish = event.submitter === finish;
    const email = resetForm.elements.email.value;
    if (!resetForm.elements.email.reportValidity()) return;
    const password = resetForm.elements.password.value;
    if (isFinish && password !== resetForm.elements.confirm.value) {
        message.textContent = 'The two passwords must match.';
        return;
    }
    request.disabled = finish.disabled = confirm.disabled = true;
    try {
        const response = isFinish
            ? await post('/api/password/reset', {email, code: resetForm.elements.code.value, password})
            : await post('/api/password/forgot', {email});
        if (response.ok && isFinish) {
            leavePasswordReset();
            authForm.elements.email.value = email;
            authMessage.textContent = response.message;
        } else {
            message.textContent = response.message;
            if (response.ok) { toggleResetFields(true); resetForm.elements.code.focus(); }
        }
    } catch {
        message.textContent = 'Could not reach Mini Job Portal. Try again.';
    } finally {
        request.disabled = finish.disabled = confirm.disabled = false;
    }
});

authForm.addEventListener('submit', event => {
    event.preventDefault();
    handleAction(document.getElementById('auth-submit'), authMessage, async () => {
        const result = await post('/api/' + authMode, new FormData(authForm));
        authMessage.textContent = result.message;
        if (result.ok) { authForm.reset(); await loadSession(); }
    });
});

document.getElementById('logout-button').addEventListener('click', event => {
    handleAction(event.currentTarget, authMessage, async () => {
        const result = await post('/api/logout', {});
        authMessage.textContent = result.message;
        if (result.ok) { setAuthMode('login'); await loadSession(); }
    });
});

verifyForm.addEventListener('submit', event => {
    event.preventDefault();
    handleAction(verifyForm.querySelector('button'), authMessage, async () => {
        const result = await post('/api/verify', new FormData(verifyForm));
        authMessage.textContent = result.message;
        if (result.ok) { verifyForm.reset(); await loadSession(); }
    });
});

document.getElementById('send-code').addEventListener('click', event => {
    handleAction(event.currentTarget, authMessage, async () => {
        authMessage.textContent = (await post('/api/verify', {code: ''})).message;
    });
});

jobForm.addEventListener('submit', event => {
    event.preventDefault();
    handleAction(jobForm.querySelector('button'), jobMessage, async () => {
        const result = await post('/api/jobs', new FormData(jobForm));
        jobMessage.textContent = result.message;
        if (result.ok) { jobForm.reset(); await loadJobs(); }
    });
});

async function loadApplications() {
    const list = document.getElementById('admin-applications');
    const response = await fetch('/api/admin/applications');
    if (!response.ok) { list.textContent = 'Could not load applications.'; return; }
    const records = await response.json();
    list.replaceChildren();
    if (!records.length) list.append(node('p', 'No applications yet.'));
    for (const item of records) {
        const card = node('article', '', 'review');
        card.append(node('h4', item.name + ' · ' + item.job), node('p', item.email),
            node('p', 'Submitted ' + new Date(item.submitted).toLocaleString()));
        if (item.resumeId) {
            const link = node('a', 'Download résumé');
            link.href = '/api/admin/resumes/' + encodeURIComponent(item.resumeId);
            card.append(link);
        } else card.append(node('p', 'No résumé attached.'));
        list.append(card);
    }
}
document.getElementById('refresh-applications').addEventListener('click', event =>
    handleAction(event.currentTarget, document.getElementById('admin-applications'), loadApplications));

form.addEventListener('submit', async event => {
    event.preventDefault();
    if (saving || submit.disabled) return;
    const file = form.elements.resumeFile.files[0];
    if (!file || !file.name.toLowerCase().endsWith('.pdf') || file.size > 2 * 1024 * 1024) {
        result.textContent = 'Upload a PDF résumé no larger than 2 MB.';
        return;
    }
    saving = true;
    submit.disabled = true;
    result.textContent = 'Submitting application.';
    try {
        const bytes = new Uint8Array(await file.arrayBuffer());
        let binary = '';
        for (let i = 0; i < bytes.length; i += 16384) binary += String.fromCharCode(...bytes.subarray(i, i + 16384));
        const resume = btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
        const response = await post('/api/applications', {
            jobId: form.elements.jobId.value, name: form.elements.name.value, resume
        });
        result.textContent = response.message;
        if (response.ok) {
            form.elements.name.value = '';
            form.elements.resumeFile.value = '';
        }
    } catch {
        result.textContent = 'Could not submit your application. Check the server and try again.';
    } finally {
        saving = false;
        syncFormStatus();
    }
});

loadSession().catch(() => { authMessage.textContent = 'Could not check sign-in.'; });
search.addEventListener('input', renderJobs);
postedFilter.addEventListener('change', renderJobs);
loadJobs();
setInterval(loadJobs, 30_000);
