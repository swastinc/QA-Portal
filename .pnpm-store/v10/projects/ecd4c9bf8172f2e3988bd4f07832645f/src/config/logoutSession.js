import { useIdleTimer } from "react-idle-timer";
import { expireSession } from "./authSession";

export function IdleLogoutHandler() {
  const { isLeader } = useIdleTimer({
    timeout: 30 * 60 * 1000,
    onIdle: () => { if (isLeader()) expireSession(); },
    debounce: 500,
    crossTab: true,
    leaderElection: true,
    syncTimers: 1000,
  });
  return null;
}
