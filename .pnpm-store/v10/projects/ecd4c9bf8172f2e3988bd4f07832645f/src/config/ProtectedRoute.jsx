// src/config/ProtectedRoute.jsx
import React, { useEffect, useState } from "react";
import { Navigate } from "react-router-dom";
import { initializeSession } from "./authSession";
import { IdleLogoutHandler } from "./logoutSession";

export default function ProtectedRoute({ children }) {
  const [checking, setChecking] = useState(true);
  const [allowed, setAllowed] = useState(false);

  useEffect(() => {
    let cancelled = false;

    async function checkSession() {
      try {
        const hasAccount = !!await initializeSession();

        if (!cancelled) {
          setAllowed(hasAccount);
          setChecking(false);
        }
      } catch {
        if (!cancelled) {
          setAllowed(false);
          setChecking(false);
        }
      }
    }

    checkSession();

    return () => {
      cancelled = true;
    };
  }, []);

  if (checking) {
    return (
   <div className="min-h-screen grid place-items-center text-sm text-gray-600">
        
      </div>
    );
  }

  if (!allowed) {
    return <Navigate to="/login?reason=no_session" replace />;
  }

  return <><IdleLogoutHandler />{children}</>;
}
