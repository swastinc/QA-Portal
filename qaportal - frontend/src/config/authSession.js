// Only a user profile and a CSRF request token are held in JS memory.
const sessionFetch = window.fetch.bind(window);
let account = null;
let initialized = false;
let sessionRequest = null;
let csrf = null;
let csrfRequest = null;
let sessionEnded = false;
export const SESSION_END_STORAGE_KEY = "qa-portal:session-end";

export function getPendingLoginReason() {
  try {
    const event = JSON.parse(localStorage.getItem(SESSION_END_STORAGE_KEY) || "null");
    if (Date.now() - event?.at > 30 * 24 * 60 * 60 * 1000) return null;
    return event?.reason === "manual_logout" || event?.reason === "session_expired"
      ? event.reason : null;
  } catch {
    return null;
  }
}

// Remove credentials left behind by the former browser MSAL implementation.
for (const storageName of ["sessionStorage", "localStorage"]) {
  try {
    const storage = window[storageName];
    for (const key of Object.keys(storage)) {
      if (key.startsWith("msal.") || /-(accesstoken[^-]*|idtoken|refreshtoken)-/i.test(key)
          || /^qa_portal_(tab_active|last_signed_in|last_active|sso_|manual_login|cross_tab_auth)/.test(key)
          || key === "user" || key === "isAuthenticated") storage.removeItem(key);
    }
  } catch {
    // Browser storage is optional for the BFF session.
  }
}

export function clearSession() {
  account = null;
  csrf = null;
  initialized = false;
}

export function endLocalSession(reason, { broadcast = true } = {}) {
  if (sessionEnded) return;
  sessionEnded = true;
  clearSession();
  if (!broadcast) return;
  try {
    localStorage.setItem(SESSION_END_STORAGE_KEY, JSON.stringify({ reason, at: Date.now() }));
  } catch {
    // The server session is the authority even if browser storage is disabled.
  }
}

export async function initializeSession({ force = false } = {}) {
  if (sessionEnded) return null;
  if (sessionRequest) return sessionRequest;
  if (initialized && !force) return account;
  sessionRequest = (async () => {
    const response = await sessionFetch("/api/auth/session", {
      credentials: "same-origin", cache: "no-store", headers: { Accept: "application/json" },
    });
    if (response.status === 401) {
      account = null;
    } else {
      if (!response.ok) throw new Error("Unable to check your sign-in session. Please try again.");
      const session = await response.json();
      account = session.authenticated ? session.user : null;
      if (account) {
        try { localStorage.removeItem(SESSION_END_STORAGE_KEY); } catch { /* optional storage */ }
      }
    }
    initialized = true;
    return account;
  })().finally(() => { sessionRequest = null; });
  return sessionRequest;
}

export function getSessionAccount() { return account; }

export async function requireSession() {
  if (!await initializeSession()) {
    const error = new Error("Your session has expired. Please sign in again.");
    error.status = 401;
    throw error;
  }
  return true;
}

export async function getCsrfRequestToken({ force = false } = {}) {
  if (csrfRequest) return csrfRequest;
  if (csrf && !force) return csrf;
  csrfRequest = (async () => {
    const response = await sessionFetch("/api/auth/csrf", {
      credentials: "same-origin", cache: "no-store", headers: { Accept: "application/json" },
    });
    if (!response.ok) throw new Error("Unable to prepare the request. Please refresh the page.");
    csrf = await response.json();
    return csrf;
  })().finally(() => { csrfRequest = null; });
  return csrfRequest;
}

export function loginWithRedirect(reason) {
  const query = reason === "manual_logout" || reason === "session_expired"
    ? `?reason=${reason}` : "";
  window.location.assign(`/api/auth/login${query}`);
}

async function endSession(reason) {
  const protection = await getCsrfRequestToken({ force: true });
  const query = reason === "session_expired" ? "?reason=session_expired" : "";
  const response = await sessionFetch(`/api/auth/logout${query}`, {
    method: "POST", credentials: "same-origin",
    headers: { [protection.headerName]: protection.token },
  });
  if (!response.ok && response.status !== 401) throw new Error("Unable to sign out. Please try again.");
}

export async function logout() {
  const protection = await getCsrfRequestToken({ force: true });
  endLocalSession("manual_logout");
  const form = document.createElement("form");
  form.method = "POST";
  form.action = "/api/auth/logout";
  const csrfField = document.createElement("input");
  csrfField.type = "hidden";
  csrfField.name = protection.parameterName || "_csrf";
  csrfField.value = protection.token;
  form.appendChild(csrfField);
  document.body.appendChild(form);
  form.submit();
}

export async function expireSession() {
  try {
    await endSession("session_expired");
  } catch {
    // Keep the tab locked if the network fails; the server timeout still applies.
  }
  endLocalSession("session_expired");
  window.location.replace("/login?reason=session_expired");
}

export async function clearClientSessionForFreshLogin() {
  await endSession("session_expired");
  endLocalSession("session_expired");
}
