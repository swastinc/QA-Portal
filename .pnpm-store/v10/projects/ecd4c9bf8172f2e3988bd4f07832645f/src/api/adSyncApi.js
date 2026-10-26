import axios from "axios";

export async function syncAdUsers() {
  const response = await axios.post("/api/ad-sync/sync-group-users", {});
  return response.data;
}
