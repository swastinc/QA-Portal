import React from "react";
import ReactDOM from "react-dom/client";
import { BrowserRouter, Routes, Route, Navigate } from "react-router-dom";
import { Provider } from "react-redux";
import LoginPage from "./components/Login";
import HomePage from "./components/Home";
import ProtectedRoute from "./config/ProtectedRoute";
import { store } from "./config/store";
import { initializeSession, getSessionAccount, endLocalSession, SESSION_END_STORAGE_KEY } from "./config/authSession";
import { installApiAuth } from "./api/installApiAuth";
import "./index.css";
import { isLegacyAuthKey, verifyLegacyAuthCleanup } from "./config/legacyAuthCleanup";

async function bootstrapApp() {
  try { await initializeSession(); } catch {
    // Routes provide a recoverable sign-in screen if the backend is unavailable.
  }
  ReactDOM.createRoot(document.getElementById("root")).render(
    <React.StrictMode>
      <Provider store={store}>
        <BrowserRouter>
          <Routes>
            <Route path="/" element={<LoginPage />} />
            <Route path="/login" element={<LoginPage />} />
            <Route path="/auth/callback" element={<Navigate to="/home" replace />} />
            <Route path="/home" element={<ProtectedRoute><HomePage /></ProtectedRoute>} />
            <Route path="*" element={<Navigate to="/login" replace />} />
          </Routes>
        </BrowserRouter>
      </Provider>
    </React.StrictMode>
  );
}

installApiAuth();
bootstrapApp();
window.addEventListener("focus", async () => {
  verifyLegacyAuthCleanup();
  const previous = getSessionAccount();
  try {
    const current = await initializeSession({ force: true });
    if (previous?.id !== current?.id) window.location.replace(current ? "/home" : "/login");
  } catch {
    // A temporary connection failure does not change the authenticated identity.
  }
});
window.addEventListener("storage", (event) => {
  if (isLegacyAuthKey(event.key)) verifyLegacyAuthCleanup();
  if (event.key !== SESSION_END_STORAGE_KEY || !event.newValue) return;
  let reason = "session_expired";
  try {
    if (JSON.parse(event.newValue).reason === "manual_logout") reason = "manual_logout";
  } catch {
    // Unknown events fail closed to the expired-session login screen.
  }
  endLocalSession(reason, { broadcast: false });
  window.location.replace(`/login?reason=${reason}`);
});
