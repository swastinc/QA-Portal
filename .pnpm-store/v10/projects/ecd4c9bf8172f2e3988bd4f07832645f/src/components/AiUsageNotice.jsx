import { useEffect, useState } from "react";

export default function AiUsageNotice() {
  const [usage, setUsage] = useState(null);
  useEffect(() => {
    let active = true;
    let latestRequest = 0;
    const refresh = async () => {
      const requestId = ++latestRequest;
      if (active) setUsage(null);
      try {
        const response = await fetch("/api/ai/usage", { cache: "no-store" });
        const data = response.ok ? await response.json() : null;
        if (active && requestId === latestRequest) setUsage(data);
      } catch { if (active && requestId === latestRequest) setUsage(null); }
    };
    refresh();
    const timer = setInterval(refresh, 30000);
    window.addEventListener("ai-usage-changed", refresh);
    window.addEventListener("focus", refresh);
    return () => {
      active = false;
      clearInterval(timer);
      window.removeEventListener("ai-usage-changed", refresh);
      window.removeEventListener("focus", refresh);
    };
  }, []);
  return <div className="px-3 py-2 text-xs bg-indigo-50 text-indigo-900" role="status">
    {usage?.limit ?? 20} AI calls/day • {usage ? `${usage.remaining} remaining` : "Usage unavailable"}
    {" • "}Resets midnight IST
    {usage?.remaining === 0 && <strong> Daily limit reached. Please try again tomorrow.</strong>}
  </div>;
}
