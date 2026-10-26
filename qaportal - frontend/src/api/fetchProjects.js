// src/api/fetchProjects.js
import { createUnauthorizedSessionError } from "./backendAuth";

const BASE_URL = window.location.origin;

async function readErrorBody(response) {
  try {
    const text = await response.text();
    return text || response.statusText || "Request failed";
  } catch {
    return response.statusText || "Request failed";
  }
}

export async function fetchProjects(
  api = `${BASE_URL}/api/ado/projects`,
  opts = {}
) {
  const {
    headers: optsHeaders,
    ...fetchOptions
  } = opts;

  const response = await fetch(api, {
    method: "GET",
    credentials: "include",
    cache: "no-store",
    ...fetchOptions,
    headers: {
      Accept: "application/json",
      ...(optsHeaders || {}),
    },
  });

  if (response.status === 401) {
    const error = createUnauthorizedSessionError(
      "Session expired. Please sign in again.",
      "ado-projects"
    );
    error.code = "BACKEND_UNAUTHORIZED";
    throw error;
  }

  if (response.status === 403) {
    const error = new Error("Forbidden. You do not have access.");
    error.status = 403;
    error.code = "BACKEND_FORBIDDEN";
    throw error;
  }

  if (!response.ok) {
    const text = await readErrorBody(response);
    const error = new Error(
      `fetchProjects failed HTTP ${response.status}${text ? `: ${text}` : ""}`
    );
    error.status = response.status;
    error.code = "BACKEND_ERROR";
    throw error;
  }

  return response.json();
}
