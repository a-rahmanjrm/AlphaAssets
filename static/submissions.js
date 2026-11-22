/* =====================================================
   Submissions Page Management
   ===================================================== */

let allSubmissions = [];
let currentSubmissionId = null;
const loadingState = document.getElementById('loadingState');
const emptyState = document.getElementById('emptyState');
const submissionsTableContainer = document.getElementById('submissionsTableContainer');
const submissionsCardsContainer = document.getElementById('submissionsCardsContainer');
const submissionsBody = document.getElementById('submissionsBody');
const submissionsCards = document.getElementById('submissionsCards');
const statusFilter = document.getElementById('statusFilter');
const detailModal = document.getElementById('detailModal');
const detailContent = document.getElementById('detailContent');
const deleteBtn = document.getElementById('deleteBtn');

/* =====================================================
   Initialization
   ===================================================== */

document.addEventListener('DOMContentLoaded', () => {
    loadSubmissions();
    setupEventListeners();
    checkViewport();
    window.addEventListener('resize', checkViewport);
});

/* =====================================================
   Event Listeners
   ===================================================== */

function setupEventListeners() {
    statusFilter.addEventListener('change', filterSubmissions);
}

/* =====================================================
   Load Submissions
   ===================================================== */

async function loadSubmissions() {
    try {
        showLoadingState();
        
        const response = await fetch('/api/get-submissions');
        const data = await response.json();

        if (data.success) {
            allSubmissions = data.submissions;
            renderSubmissions(allSubmissions);
        } else {
            throw new Error(data.message || 'Failed to load submissions');
        }
    } catch (error) {
        console.error('Error loading submissions:', error);
        showErrorState(error.message);
    }
}

/* =====================================================
   Filter Submissions
   ===================================================== */

function filterSubmissions() {
    const selectedStatus = statusFilter.value;
    
    if (!selectedStatus) {
        renderSubmissions(allSubmissions);
    } else {
        const filtered = allSubmissions.filter(sub => sub.status === selectedStatus);
        renderSubmissions(filtered);
    }
}

/* =====================================================
   Render Submissions
   ===================================================== */

function renderSubmissions(submissions) {
    if (submissions.length === 0) {
        showEmptyState();
        return;
    }

    clearLoadingState();
    renderTable(submissions);
    renderCards(submissions);
    updateViewport();
}

function renderTable(submissions) {
    submissionsBody.innerHTML = submissions.map(sub => `
        <tr>
            <td>#${sub.id}</td>
            <td>${escapeHtml(sub.name)}</td>
            <td>${escapeHtml(sub.email)}</td>
            <td>${escapeHtml(sub.subject.substring(0, 30))}${sub.subject.length > 30 ? '...' : ''}</td>
            <td>
                <span class="status-badge ${sub.status}">
                    ${capitalizeStatus(sub.status)}
                </span>
            </td>
            <td>${formatDate(sub.created_at)}</td>
            <td>
                <div class="table-actions">
                    <button class="action-btn action-btn-view" onclick="openDetailModal(${sub.id})">
                        View
                    </button>
                </div>
            </td>
        </tr>
    `).join('');

    submissionsTableContainer.style.display = 'block';
}

function renderCards(submissions) {
    submissionsCards.innerHTML = submissions.map(sub => `
        <div class="submission-card" onclick="openDetailModal(${sub.id})">
            <div class="card-row">
                <span class="card-label">ID</span>
                <span class="card-value">#${sub.id}</span>
            </div>
            <div class="card-row">
                <span class="card-label">Name</span>
                <span class="card-value">${escapeHtml(sub.name)}</span>
            </div>
            <div class="card-row">
                <span class="card-label">Email</span>
                <span class="card-value">${escapeHtml(sub.email)}</span>
            </div>
            <div class="card-row">
                <span class="card-label">Subject</span>
                <span class="card-value">${escapeHtml(sub.subject)}</span>
            </div>
            <div class="card-row">
                <span class="card-label">Status</span>
                <span class="card-value">
                    <span class="status-badge ${sub.status}">
                        ${capitalizeStatus(sub.status)}
                    </span>
                </span>
            </div>
            <div class="card-row">
                <span class="card-label">Submitted</span>
                <span class="card-value">${formatDate(sub.created_at)}</span>
            </div>
            <div class="card-actions">
                <button class="action-btn action-btn-view" onclick="openDetailModal(${sub.id}); event.stopPropagation();">
                    View Details
                </button>
            </div>
        </div>
    `).join('');

    submissionsCardsContainer.style.display = 'block';
}

/* =====================================================
   Modal Functions
   ===================================================== */

async function openDetailModal(submissionId) {
    try {
        currentSubmissionId = submissionId;
        
        const response = await fetch(`/api/get-submission/${submissionId}`);
        const data = await response.json();

        if (data.success) {
            const sub = data.submission;
            displayDetailContent(sub);
            detailModal.style.display = 'flex';
            document.body.style.overflow = 'hidden';
        } else {
            throw new Error(data.message || 'Failed to load submission details');
        }
    } catch (error) {
        console.error('Error loading submission:', error);
        alert('Failed to load submission details: ' + error.message);
    }
}

function displayDetailContent(submission) {
    detailContent.innerHTML = `
        <div class="detail-row">
            <div class="detail-label">Submission ID</div>
            <div class="detail-value">#${submission.id}</div>
        </div>
        <div class="detail-row">
            <div class="detail-label">Name</div>
            <div class="detail-value">${escapeHtml(submission.name)}</div>
        </div>
        <div class="detail-row">
            <div class="detail-label">Email</div>
            <div class="detail-value">
                <a href="mailto:${escapeHtml(submission.email)}" style="color: var(--primary-color);">
                    ${escapeHtml(submission.email)}
                </a>
            </div>
        </div>
        ${submission.phone ? `
            <div class="detail-row">
                <div class="detail-label">Phone</div>
                <div class="detail-value">
                    <a href="tel:${submission.phone}" style="color: var(--primary-color);">
                        ${escapeHtml(submission.phone)}
                    </a>
                </div>
            </div>
        ` : ''}
        <div class="detail-row">
            <div class="detail-label">Subject</div>
            <div class="detail-value">${escapeHtml(submission.subject)}</div>
        </div>
        <div class="detail-row">
            <div class="detail-label">Message</div>
            <div class="detail-value" style="white-space: pre-wrap; line-height: 1.6;">
                ${escapeHtml(submission.message)}
            </div>
        </div>
        <div class="detail-row">
            <div class="detail-label">Status</div>
            <div class="detail-value">
                <select id="statusSelect" class="filter-select" style="width: auto;">
                    <option value="pending" ${submission.status === 'pending' ? 'selected' : ''}>Pending</option>
                    <option value="reviewed" ${submission.status === 'reviewed' ? 'selected' : ''}>Reviewed</option>
                    <option value="resolved" ${submission.status === 'resolved' ? 'selected' : ''}>Resolved</option>
                </select>
            </div>
        </div>
        <div class="detail-row">
            <div class="detail-label">Submitted On</div>
            <div class="detail-value">${formatDateDetailed(submission.created_at)}</div>
        </div>
    `;

    // Add event listener for status change
    const statusSelect = document.getElementById('statusSelect');
    statusSelect.addEventListener('change', async () => {
        await updateSubmissionStatus(currentSubmissionId, statusSelect.value);
    });
}

function closeDetailModal() {
    detailModal.style.display = 'none';
    document.body.style.overflow = 'auto';
    currentSubmissionId = null;
}

async function deleteSubmission() {
    if (!currentSubmissionId) return;

    if (!confirm('Are you sure you want to delete this submission? This action cannot be undone.')) {
        return;
    }

    try {
        const response = await fetch(`/api/delete-submission/${currentSubmissionId}`, {
            method: 'DELETE'
        });

        const data = await response.json();

        if (data.success) {
            closeDetailModal();
            allSubmissions = allSubmissions.filter(sub => sub.id !== currentSubmissionId);
            filterSubmissions();
            alert('Submission deleted successfully');
        } else {
            throw new Error(data.message || 'Failed to delete submission');
        }
    } catch (error) {
        console.error('Error deleting submission:', error);
        alert('Failed to delete submission: ' + error.message);
    }
}

async function updateSubmissionStatus(submissionId, newStatus) {
    try {
        const response = await fetch(`/api/update-submission/${submissionId}`, {
            method: 'PUT',
            headers: {
                'Content-Type': 'application/json'
            },
            body: JSON.stringify({ status: newStatus })
        });

        const data = await response.json();

        if (data.success) {
            // Update the submission in the list
            const submission = allSubmissions.find(sub => sub.id === submissionId);
            if (submission) {
                submission.status = newStatus;
            }
            // Don't re-render to keep modal open
            console.log('Status updated successfully');
        } else {
            throw new Error(data.message || 'Failed to update status');
        }
    } catch (error) {
        console.error('Error updating status:', error);
        alert('Failed to update status: ' + error.message);
    }
}

/* =====================================================
   View State Management
   ===================================================== */

function checkViewport() {
    const isMobile = window.innerWidth <= 768;
    
    if (isMobile) {
        submissionsTableContainer.style.display = 'none';
        submissionsCardsContainer.style.display = 'block';
    } else {
        submissionsTableContainer.style.display = 'block';
        submissionsCardsContainer.style.display = 'none';
    }
}

function updateViewport() {
    checkViewport();
}

/* =====================================================
   State Display Functions
   ===================================================== */

function showLoadingState() {
    loadingState.style.display = 'block';
    emptyState.style.display = 'none';
    submissionsTableContainer.style.display = 'none';
    submissionsCardsContainer.style.display = 'none';
}

function clearLoadingState() {
    loadingState.style.display = 'none';
}

function showEmptyState() {
    loadingState.style.display = 'none';
    emptyState.style.display = 'block';
    submissionsTableContainer.style.display = 'none';
    submissionsCardsContainer.style.display = 'none';
}

function showErrorState(message) {
    loadingState.style.display = 'none';
    emptyState.style.display = 'block';
    emptyState.innerHTML = `
        <span class="empty-icon">⚠️</span>
        <h3>Error Loading Submissions</h3>
        <p>${escapeHtml(message)}</p>
        <button class="btn-secondary" onclick="location.reload()">Try Again</button>
    `;
}

/* =====================================================
   Utility Functions
   ===================================================== */

function formatDate(dateString) {
    try {
        const date = new Date(dateString);
        const today = new Date();
        const yesterday = new Date(today);
        yesterday.setDate(yesterday.getDate() - 1);

        if (date.toDateString() === today.toDateString()) {
            return date.toLocaleTimeString('en-US', { hour: '2-digit', minute: '2-digit' });
        } else if (date.toDateString() === yesterday.toDateString()) {
            return 'Yesterday';
        } else if (today.getFullYear() === date.getFullYear()) {
            return date.toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
        } else {
            return date.toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: '2-digit' });
        }
    } catch (e) {
        return dateString;
    }
}

function formatDateDetailed(dateString) {
    try {
        const date = new Date(dateString);
        return date.toLocaleString('en-US', {
            weekday: 'long',
            year: 'numeric',
            month: 'long',
            day: 'numeric',
            hour: '2-digit',
            minute: '2-digit',
            second: '2-digit'
        });
    } catch (e) {
        return dateString;
    }
}

function capitalizeStatus(status) {
    return status.charAt(0).toUpperCase() + status.slice(1);
}

function escapeHtml(text) {
    const div = document.createElement('div');
    div.textContent = text;
    return div.innerHTML;
}

/* =====================================================
   Keyboard Shortcuts
   ===================================================== */

document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && detailModal.style.display === 'flex') {
        closeDetailModal();
    }
});

/* =====================================================
   Auto-refresh (Optional)
   ===================================================== */

// Uncomment to auto-refresh submissions every 30 seconds
// setInterval(() => {
//     loadSubmissions();
// }, 30000);
