
import { createUnauthorizedSessionError, isUnauthorizedPayloadMessage } from "./backendAuth";

const BASE_URL = window.location.origin;
const ENDPOINT = "/api/confidence/calculate";

async function readErrorBody(response) {
  try {
    const text = await response.text();
    return text || response.statusText || "Request failed";
  } catch {
    return response.statusText || "Request failed";
  }
}

export async function fetchConfidenceScore({ apiBase = `${BASE_URL}${ENDPOINT}`, organization, project, tag = "", buildName = "", signal }) {
  if (!organization || !project) {
    throw new Error("Organization and project are required.");
  }

  const params = new URLSearchParams({
    organization,
    project,
  });

  if (tag && String(tag).trim()) {
    params.append("tag", String(tag).trim());
  }

  if (buildName && String(buildName).trim()) {
    params.append("buildName", String(buildName).trim());
  }

  async function requestWithSession() {
    const response = await fetch(`${apiBase}?${params.toString()}`, {
      method: "GET",
      credentials: "include",
      headers: {
        Accept: "application/json",
      },
      signal,
    });

    if (response.status === 401) {
      const errorText = await readErrorBody(response);

      throw createUnauthorizedSessionError(errorText, "confidence");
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

        throw createUnauthorizedSessionError(errorText, "confidence");
      }

      const error = new Error(
        `Confidence Score API Error ${response.status}: ${errorText}`
      );
      error.status = response.status;
      throw error;
    }

    return response.json();
  }

  const payload = await requestWithSession();
  const score = Number(payload?.confidenceScore);

  if (!Number.isFinite(score)) {
    throw new Error("Confidence score response did not include a valid number.");
  }

  return score;
}
