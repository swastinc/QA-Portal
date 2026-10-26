
// src/api/fetchDailyBugStatsApi.js

import { createUnauthorizedSessionError, isUnauthorizedPayloadMessage } from "./backendAuth";

const BASE = window.location.origin;
const ENDPOINT = "/api/bugStats";

async function readErrorBody(response) {
  try {
    const text = await response.text();
    return text || response.statusText || "Request failed";
  } catch {
    return response.statusText || "Request failed";
  }
}

export async function fetchDailyBugStats({ organization, project, startDate, endDate, tagName, signal }) {
  if (!organization || !project || !startDate || !endDate || !tagName) {
    throw new Error(
      "organization, project, startDate, endDate, and tagName are required"
    );
  }

  const params = new URLSearchParams();
  params.append("organization", organization);
  params.append("project", project);
  params.append("startDate", startDate);
  params.append("endDate", endDate);
  params.append("tagName", String(tagName).trim());

  const url = `${BASE}${ENDPOINT}?${params.toString()}`;

  async function requestWithSession() {
    const res = await fetch(url, {
      method: "GET",
      credentials: "include",
      headers: {
        Accept: "application/json",
      },
      signal,
    });

    if (res.status === 401) {
      const errorText = await readErrorBody(res);

      throw createUnauthorizedSessionError(errorText, "bug-stats");
    }

    if (res.status === 403) {
      const errorText = await readErrorBody(res);
      const error = new Error(`Forbidden: ${errorText}`);
      error.status = 403;
      throw error;
    }

    if (!res.ok) {
      const errorText = await readErrorBody(res);
      if (isUnauthorizedPayloadMessage(errorText)) {

        throw createUnauthorizedSessionError(errorText, "bug-stats");
      }
      const error = new Error(
        `DailyBugStats API Error ${res.status}: ${errorText}`
      );
      error.status = res.status;
      throw error;
    }

    const payload = await res.json();

    return {
      ...payload,
      value: Array.isArray(payload?.value) ? payload.value : [],
    };
  }

  return requestWithSession();
}
