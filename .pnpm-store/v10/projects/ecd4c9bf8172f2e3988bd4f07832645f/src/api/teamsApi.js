
// src/api/teamsApi.js
import { createUnauthorizedSessionError, isUnauthorizedPayloadMessage } from "./backendAuth";

const BASE = window.location.origin;

async function readText(response) {
  return response.text().catch(() => "");
}

async function apiRequest(path, init = {}) {

  const res = await fetch(`${BASE}${path}`, {
    credentials: "include",
    ...init,
    headers: {
      Accept: "application/json",
      ...(init.headers || {}),
    },
  });

  const contentType = res.headers.get("content-type") || "";
  const payload = contentType.includes("application/json")
    ? await res.json().catch(() => null)
    : await readText(res);

  const message =
    (payload && payload.message) ||
    (typeof payload === "string" && payload) ||
    `Request failed (${res.status})`;

  if (res.status === 401) {

    throw createUnauthorizedSessionError(message, "teams");
  }

  if (!res.ok) {
    if (isUnauthorizedPayloadMessage(message)) {

      throw createUnauthorizedSessionError(message, "teams");
    }

    const error = new Error(message);
    error.status = res.status;
    throw error;
  }

  return payload;
}

export async function sendTeamsMessage({ teamId, channelId, projectId, remarks }) {
  return apiRequest(
    "/api/teams/sendMessage", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Accept: "text/plain",
      },
      body: JSON.stringify({ teamId, channelId, projectId, remarks }),
    }
  );
}

export async function sendSignOffTeamsMessage({ teamId, channelId, project, version, completedBy, dateChanged, signOffPdfLink, remarks }) {
  return apiRequest(
    "/api/teams/sendSignOffMessage", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Accept: "text/plain",
      },
      body: JSON.stringify({
        teamId,
        channelId,
        project,
        version,
        completedBy,
        dateChanged,
        signOffPdfLink,
        remarks,
      }).toString(),
    }
  );
}

export async function getAllTeamsWithChannels() {
  return apiRequest("/api/teams/allchannels", { method: "GET" });
}
