export function isLegacyAuthKey(key) {
  return typeof key === "string" && (/^msal\./i.test(key)
    || /-(accesstoken[^-]*|idtoken|refreshtoken)-/i.test(key)
    || /^(access[_-]?token|id[_-]?token|refresh[_-]?token)$/i.test(key)
    || /^qa_portal_(tab_active|last_signed_in|last_active|sso_|manual_login|cross_tab_auth)/.test(key)
    || key === "user" || key === "isAuthenticated");
}

// Never include storage keys, values, or exception messages in diagnostics.
export function cleanupLegacyAuth(host = window) {
  const result = { removed: 0, remaining: 0, unavailable: 0 };
  for (const name of ["localStorage", "sessionStorage"]) {
    try {
      const storage = host[name];
      const keys = [];
      for (let i = 0; i < storage.length; i++) keys.push(storage.key(i));
      for (const key of keys.filter(isLegacyAuthKey)) {
        try { storage.removeItem(key); } catch { /* Verify below and continue. */ }
        if (storage.getItem(key) === null) result.removed++;
      }
      for (let i = 0; i < storage.length; i++) {
        if (isLegacyAuthKey(storage.key(i))) result.remaining++;
      }
    } catch { result.unavailable++; }
  }
  return Object.freeze({ ...result, verified: result.remaining === 0 && result.unavailable === 0 });
}

let lastFailure = "";
export function verifyLegacyAuthCleanup() {
  const result = cleanupLegacyAuth();
  const failure = result.verified ? "" : JSON.stringify(result);
  if (failure && failure !== lastFailure) {
    console.warn("Legacy authentication storage cleanup could not be verified", result);
    window.dispatchEvent(new CustomEvent("qa-portal:auth-cleanup-warning", { detail: result }));
  }
  lastFailure = failure;
  return result;
}
