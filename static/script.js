/* =====================================================
   Form Submission Handling
   ===================================================== */

const contactForm = document.getElementById('contactForm');
const submitBtn = document.getElementById('submitBtn');
const btnText = document.querySelector('.btn-text');
const btnLoader = document.getElementById('btnLoader');
const successMessage = document.getElementById('successMessage');
const errorAlert = document.getElementById('errorMessage');
const errorText = document.getElementById('errorText');

// Form field references
const nameInput = document.getElementById('name');
const emailInput = document.getElementById('email');
const phoneInput = document.getElementById('phone');
const subjectInput = document.getElementById('subject');
const messageInput = document.getElementById('message');

/* =====================================================
   Form Validation
   ===================================================== */

function validateEmail(email) {
    const emailRegex = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
    return emailRegex.test(email);
}

function validatePhone(phone) {
    if (!phone) return true; // Optional field
    const phoneRegex = /^[\d\s\-\(\)\+]+$/;
    return phoneRegex.test(phone) && phone.replace(/\D/g, '').length >= 10;
}

function clearErrors() {
    document.getElementById('nameError').textContent = '';
    document.getElementById('emailError').textContent = '';
    document.getElementById('phoneError').textContent = '';
    document.getElementById('subjectError').textContent = '';
    document.getElementById('messageError').textContent = '';
    errorAlert.style.display = 'none';
    successMessage.style.display = 'none';
}

function showError(fieldId, message) {
    document.getElementById(fieldId + 'Error').textContent = message;
}

function validateForm() {
    clearErrors();
    let isValid = true;

    // Validate name
    if (!nameInput.value.trim()) {
        showError('name', 'Name is required');
        isValid = false;
    } else if (nameInput.value.trim().length < 2) {
        showError('name', 'Name must be at least 2 characters');
        isValid = false;
    }

    // Validate email
    if (!emailInput.value.trim()) {
        showError('email', 'Email is required');
        isValid = false;
    } else if (!validateEmail(emailInput.value.trim())) {
        showError('email', 'Please enter a valid email address');
        isValid = false;
    }

    // Validate phone (if provided)
    if (phoneInput.value.trim() && !validatePhone(phoneInput.value.trim())) {
        showError('phone', 'Please enter a valid phone number');
        isValid = false;
    }

    // Validate subject
    if (!subjectInput.value.trim()) {
        showError('subject', 'Subject is required');
        isValid = false;
    } else if (subjectInput.value.trim().length < 3) {
        showError('subject', 'Subject must be at least 3 characters');
        isValid = false;
    }

    // Validate message
    if (!messageInput.value.trim()) {
        showError('message', 'Message is required');
        isValid = false;
    } else if (messageInput.value.trim().length < 10) {
        showError('message', 'Message must be at least 10 characters');
        isValid = false;
    }

    return isValid;
}

/* =====================================================
   Real-time Validation
   ===================================================== */

nameInput.addEventListener('blur', () => {
    if (nameInput.value.trim()) {
        const error = document.getElementById('nameError');
        if (nameInput.value.trim().length < 2) {
            error.textContent = 'Name must be at least 2 characters';
        } else {
            error.textContent = '';
        }
    }
});

emailInput.addEventListener('blur', () => {
    if (emailInput.value.trim()) {
        const error = document.getElementById('emailError');
        if (!validateEmail(emailInput.value.trim())) {
            error.textContent = 'Please enter a valid email address';
        } else {
            error.textContent = '';
        }
    }
});

phoneInput.addEventListener('blur', () => {
    if (phoneInput.value.trim()) {
        const error = document.getElementById('phoneError');
        if (!validatePhone(phoneInput.value.trim())) {
            error.textContent = 'Please enter a valid phone number';
        } else {
            error.textContent = '';
        }
    }
});

subjectInput.addEventListener('blur', () => {
    if (subjectInput.value.trim()) {
        const error = document.getElementById('subjectError');
        if (subjectInput.value.trim().length < 3) {
            error.textContent = 'Subject must be at least 3 characters';
        } else {
            error.textContent = '';
        }
    }
});

messageInput.addEventListener('blur', () => {
    if (messageInput.value.trim()) {
        const error = document.getElementById('messageError');
        if (messageInput.value.trim().length < 10) {
            error.textContent = 'Message must be at least 10 characters';
        } else {
            error.textContent = '';
        }
    }
});

/* =====================================================
   Form Submission
   ===================================================== */

contactForm.addEventListener('submit', async (e) => {
    e.preventDefault();

    // Validate form
    if (!validateForm()) {
        return;
    }

    // Disable submit button
    submitBtn.disabled = true;
    btnText.style.display = 'none';
    btnLoader.style.display = 'flex';

    try {
        const formData = {
            name: nameInput.value.trim(),
            email: emailInput.value.trim(),
            phone: phoneInput.value.trim(),
            subject: subjectInput.value.trim(),
            message: messageInput.value.trim()
        };

        const response = await fetch('/api/submit-form', {
            method: 'POST',
            headers: {
                'Content-Type': 'application/json'
            },
            body: JSON.stringify(formData)
        });

        const data = await response.json();

        if (response.ok && data.success) {
            // Show success message
            errorAlert.style.display = 'none';
            successMessage.style.display = 'flex';

            // Reset form
            contactForm.reset();
            clearErrors();

            // Scroll to success message
            successMessage.scrollIntoView({ behavior: 'smooth', block: 'nearest' });

            // Hide success message after 5 seconds
            setTimeout(() => {
                successMessage.style.display = 'none';
            }, 5000);
        } else {
            throw new Error(data.message || 'Failed to submit form');
        }
    } catch (error) {
        console.error('Error:', error);
        errorText.textContent = error.message || 'An error occurred while submitting the form';
        errorAlert.style.display = 'flex';
        errorAlert.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    } finally {
        // Re-enable submit button
        submitBtn.disabled = false;
        btnText.style.display = 'inline';
        btnLoader.style.display = 'none';
    }
});

/* =====================================================
   Character Counter (Optional Enhancement)
   ===================================================== */

function updateCharCount(textarea) {
    const remaining = 5000 - textarea.value.length;
    if (remaining < 0) {
        textarea.value = textarea.value.substring(0, 5000);
    }
}

messageInput.addEventListener('input', () => {
    updateCharCount(messageInput);
});

/* =====================================================
   Auto-save Draft (Optional Enhancement)
   ===================================================== */

function saveDraft() {
    const draft = {
        name: nameInput.value,
        email: emailInput.value,
        phone: phoneInput.value,
        subject: subjectInput.value,
        message: messageInput.value
    };
    localStorage.setItem('formDraft', JSON.stringify(draft));
}

function loadDraft() {
    const draft = localStorage.getItem('formDraft');
    if (draft) {
        const data = JSON.parse(draft);
        nameInput.value = data.name || '';
        emailInput.value = data.email || '';
        phoneInput.value = data.phone || '';
        subjectInput.value = data.subject || '';
        messageInput.value = data.message || '';
    }
}

function clearDraft() {
    localStorage.removeItem('formDraft');
}

// Save draft every 30 seconds
setInterval(saveDraft, 30000);

// Load draft on page load
document.addEventListener('DOMContentLoaded', () => {
    loadDraft();
});

// Clear draft on successful submission
contactForm.addEventListener('submit', () => {
    setTimeout(clearDraft, 500);
});
