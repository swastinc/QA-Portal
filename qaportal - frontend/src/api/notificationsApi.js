
import { createUnauthorizedSessionError, isUnauthorizedPayloadMessage } from "./backendAuth";

const BASE = window.location.origin;
const ENDPOINT = "/api/notifications";

function stripHelperOptions(opts = {}) {
  const { base: _base, ...requestOptions } = opts;
  return requestOptions;
}

async function parseResponse(response) {
  const text = await response.text().catch(() => "");
  const contentType = response.headers.get("content-type") || "";

  if (!text) {
    return null;
  }

  if (contentType.includes("application/json")) {
    try {
      return JSON.parse(text);
    } catch {
      return text;
    }
  }

  return text;
}

async function request(url, init = {}) {

  const response = await fetch(url, {
    credentials: "include",
    ...init,
    headers: {
      Accept: "application/json",
      ...(init.headers || {}),
    },
  });

  const payload = await parseResponse(response);
  const message =
    payload?.message ||
    payload?.error ||
    (typeof payload === "string" ? payload : "") ||
    `HTTP ${response.status}`;

  if (response.status === 401) {

    throw createUnauthorizedSessionError(message, "notifications");
  }

  if (!response.ok) {
    if (isUnauthorizedPayloadMessage(message)) {

      throw createUnauthorizedSessionError(message, "notifications");
    }

    const error = new Error(message);
    error.status = response.status;
    throw error;
  }

  return payload;
}

export async function createNotification(notification = {}, opts = {}) {
  const base = opts.base || BASE;
  const requestOptions = stripHelperOptions(opts);
  const url = `${base}${ENDPOINT}`;

  return request(
    url, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        ...(requestOptions.headers || {}),
      },
      body: JSON.stringify(notification),
      ...requestOptions,
    }
  );
}

export async function fetchNotifications(userId, opts = {}) {
  if (!userId) throw new Error("userId is required");

  const base = opts.base || BASE;
  const requestOptions = stripHelperOptions(opts);
  const candidates = [
    `${base}${ENDPOINT}/user/${encodeURIComponent(userId)}`,
    `${base}${ENDPOINT}?userId=${encodeURIComponent(userId)}`,
    `${base}${ENDPOINT}/user?userId=${encodeURIComponent(userId)}`,
  ];

  let lastErr;

  for (const url of candidates) {
    try {
      const payload = await request(
        url, {
          method: "GET",
          ...requestOptions,
        }
      );
      return Array.isArray(payload) ? payload : [];
    } catch (err) {
      if (err?.status === 401) {
        throw err;
      }
      lastErr = err;
    }
  }

  throw lastErr || new Error("Unable to fetch notifications");
}

export async function markNotificationRead(id, opts = {}) {
  if (!id) throw new Error("id is required");

  const base = opts.base || BASE;
  const requestOptions = stripHelperOptions(opts);
  const candidates = [
    { method: "PATCH", url: `${base}${ENDPOINT}/${encodeURIComponent(id)}/read` },
    { method: "PUT", url: `${base}${ENDPOINT}/${encodeURIComponent(id)}/read` },
    { method: "PUT", url: `${base}${ENDPOINT}/read/${encodeURIComponent(id)}` },
  ];

  let lastErr;

  for (const { method, url } of candidates) {
    try {
      return await request(
        url, {
          method,
          ...requestOptions,
        }
      );
    } catch (err) {
      if (err?.status === 401) {
        throw err;
      }
      lastErr = err;
    }
  }

  throw lastErr || new Error("Unable to mark notification read");
}

export async function deleteNotification(id, opts = {}) {
  if (!id) throw new Error("id is required");

  const base = opts.base || BASE;
  const requestOptions = stripHelperOptions(opts);
  const url = `${base}${ENDPOINT}/${encodeURIComponent(id)}`;

  await request(
    url, {
      method: "DELETE",
      ...requestOptions,
    }
  );

  return true;
}

export default {
  createNotification,
  fetchNotifications,
  markNotificationRead,
  deleteNotification,
};
