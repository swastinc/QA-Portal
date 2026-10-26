
// src/api/fetchBugSeverity.js

import { createUnauthorizedSessionError, isUnauthorizedPayloadMessage } from "./backendAuth";

const BASE_URL = window.location.origin;
const ENDPOINT = "/api/bugs/severity-count";

async function readErrorBody(response) {
  try {
    const text = await response.text();
    return text || response.statusText || "Request failed";
  } catch {
    return response.statusText || "Request failed";
  }
}

export async function fetchBugSeverity({ organization, project, tagName, buildName, signal }) {
  if (!organization || !project || !tagName || !buildName) {
    throw new Error("organization, project, tagName, and buildName are required");
  }

  const qs = new URLSearchParams({
    organization,
    project,
    tagName,
    buildName,
  }).toString();

  const url = `${BASE_URL}${ENDPOINT}?${qs}`;

  try {
    async function requestWithSession() {
      const response = await fetch(url, {
        method: "GET",
        credentials: "include",
        headers: {
          Accept: "application/json",
        },
        signal,
      });

      if (response.status === 401) {
        const errorText = await readErrorBody(response);

        throw createUnauthorizedSessionError(errorText, "bug-severity");
      }

      if (response.status === 403) {
        const errorText = await readErrorBody(response);
        const error = new Error(`Forbidden: ${errorText}`);
        error.status = 403;
        throw error;
      }

      if (!response.ok) {
        const errorText = await readErrorBody(response);
        if (isUnauthorizedPayloadMessage(errorText)) {

          throw createUnauthorizedSessionError(errorText, "bug-severity");
        }
        const error = new Error(
          `Bug Severity API Error ${response.status}: ${errorText}`
        );
        error.status = response.status;
        throw error;
      }

      return response.json();
    }

    return requestWithSession();
  } catch (err) {
    if (err.name === "AbortError") {
      return null;
    }

    throw err;
  }
}
