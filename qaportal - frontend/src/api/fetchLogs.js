
import { createUnauthorizedSessionError, isUnauthorizedPayloadMessage } from "./backendAuth";

export async function fetchBuildLogs() {
  const url = `${window.location.origin}/api/builds/logs`;

  async function requestWithSession() {
    const response = await fetch(url, {
      method: "GET",
      credentials: "include",
      headers: {
        Accept: "application/json",
      },
    });

    if (response.status === 401) {
      const text = await response.text().catch(() => "");

      throw createUnauthorizedSessionError(
        text || "Unauthorized. Please sign in again.",
        "logs"
      );
    }

    if (!response.ok) {
      const text = await response.text().catch(() => "");
      if (isUnauthorizedPayloadMessage(text)) {

        throw createUnauthorizedSessionError(
          text || "Unauthorized. Please sign in again.",
          "logs"
        );
      }

      throw new Error(
        `Failed to fetch build logs (${response.status})${text ? `: ${text}` : ""}`
      );
    }

    return response.json();
  }

  try {
    return await requestWithSession();
  } catch (error) {
    console.error("Error fetching build logs:", error);
    return null;
  }
}
