import {
  createUnauthorizedError,
  notifyUnauthorizedSession,
  shouldTriggerReauthentication,
} from "../config/unauthorizedSession";

export function isUnauthorizedPayloadMessage(message) {
  return /401\s+unauthorized|token is expired|token is invalid|not trusted|expired or invalid|unauthorized/i.test(String(message || ""));
}

export function createUnauthorizedSessionError(message, source = "api") {
  const error = createUnauthorizedError(message || "Unauthorized. Please sign in again.");
  if (shouldTriggerReauthentication(error.message)) {
    notifyUnauthorizedSession({ message: error.message, source });
  }
  return error;
}
