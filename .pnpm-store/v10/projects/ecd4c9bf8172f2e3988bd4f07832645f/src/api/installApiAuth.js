import axios from "axios";
import { getCsrfRequestToken } from "../config/authSession";
import { notifyUnauthorizedSession } from "../config/unauthorizedSession";

let installed = false;
const isWrite = (method = "GET") => !/^(GET|HEAD|OPTIONS)$/i.test(method);

function isBackendApiUrl(url, baseURL = window.location.origin) {
  try {
    const resolved = new URL(url, new URL(baseURL, window.location.origin));
    return resolved.origin === window.location.origin && resolved.pathname.startsWith("/api/");
  } catch { return false; }
}

function stripCredentials(headers) {
  for (const name of [...headers.keys()]) {
    if (/authorization|access[-_]?token|credential|api[-_]?key/i.test(name)) headers.delete(name);
  }
  return headers;
}

function reportUnauthorized() {
  notifyUnauthorizedSession({ source: "api" });
}

export function installApiAuth() {
  if (installed) return;
  installed = true;
  const originalFetch = window.fetch.bind(window);
  window.fetch = async (input, init) => {
    const request = new Request(input, init);
    if (!isBackendApiUrl(request.url)) return originalFetch(input, init);
    const retry = request.clone();
    const headers = stripCredentials(new Headers(request.headers));
    if (isWrite(request.method)) {
      const protection = await getCsrfRequestToken();
      headers.set(protection.headerName, protection.token);
    }
    let response = await originalFetch(new Request(request, { headers, credentials: "same-origin" }));
    // A CSRF rejection occurs before the operation, so it is safe to retry once.
    if (response.status === 403 && isWrite(request.method)) {
      const rejection = await response.clone().json().catch(() => null);
      if (rejection?.code === "CSRF_INVALID") {
        const protection = await getCsrfRequestToken({ force: true });
        headers.set(protection.headerName, protection.token);
        response = await originalFetch(new Request(retry, { headers, credentials: "same-origin" }));
      }
    }
    if (response.status === 401) reportUnauthorized();
    return response;
  };
  axios.interceptors.request.use(async (config) => {
    if (!isBackendApiUrl(config.url || "", config.baseURL)) return config;
    const headers = stripCredentials(new Headers(config.headers?.toJSON?.() || config.headers || {}));
    if (isWrite(config.method)) {
      const protection = await getCsrfRequestToken({ force: Boolean(config._csrfRetry) });
      headers.set(protection.headerName, protection.token);
    }
    config.headers = axios.AxiosHeaders.from(Object.fromEntries(headers));
    config.withCredentials = true;
    return config;
  });
  axios.interceptors.response.use((response) => response, async (error) => {
    const config = error?.config;
    if (config && isBackendApiUrl(config.url || "", config.baseURL)) {
      if (error.response?.status === 403 && error.response.data?.code === "CSRF_INVALID" && !config._csrfRetry) {
        config._csrfRetry = true;
        return axios(config);
      }
      if (error.response?.status === 401) reportUnauthorized();
      if (config.headers) config.headers.clear();
    }
    throw error;
  });
}
