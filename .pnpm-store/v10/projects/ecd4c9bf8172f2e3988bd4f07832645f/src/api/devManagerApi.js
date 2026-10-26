
import { createUnauthorizedSessionError, isUnauthorizedPayloadMessage } from "./backendAuth";

const BUILD_API = `${window.location.origin}/api/builds`;

async function parseResponse(res) {
  const text = await res.text().catch(() => "");
  try {
    return text ? JSON.parse(text) : {};
  } catch {
    return text;
  }
}

async function requestWithRetry(url, init, source) {

  const res = await fetch(url, {
    ...init,
    credentials: "include",
    headers: {
      Accept: "application/json",
      ...(init.headers || {}),
    },
  });

  const payload = await parseResponse(res);
  const message =
    (typeof payload === "object" && payload?.message) ||
    (typeof payload === "string" && payload) ||
    `Request failed (${res.status})`;

  if (res.status === 401) {

    throw createUnauthorizedSessionError(message, source);
  }

  if (!res.ok) {
    if (isUnauthorizedPayloadMessage(message)) {

      throw createUnauthorizedSessionError(message, source);
    }

    const error = new Error(message);
    error.status = res.status;
    throw error;
  }

  return payload;
}

export async function approveBuildRpc(id, { notes, note } = {}) {
  const finalNotes = String(notes ?? note ?? "").trim();
  const params = new URLSearchParams({
    id: String(id || "").trim(),
    notes: finalNotes,
  });

  return requestWithRetry(
    `${BUILD_API}/final?${params.toString()}`, { method: "POST" }, "dev-manager"
  );
}

export async function rejectBuildRpc(
  id,
  { approvedBy, note } = {}
) {
  if (!id) {
    throw new Error("Build id is required");
  }

  return requestWithRetry(
    `${BUILD_API}/${encodeURIComponent(id)}/reject`, {
      method: "PATCH",
      headers: {
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        approvedBy: String(approvedBy || "").trim(),
        note: String(note || "").trim(),
      }),
    }, "dev-manager"
  );
}
