package com.nathcorp.QAPortal.service;

import com.azure.cosmos.*;
import com.azure.cosmos.models.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.http.HttpStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;

@Service
@Profile("!test")
public class AiQuotaService implements AutoCloseable {
    public static final int DAILY_LIMIT = 10;
    public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private final CosmosClient client;
    private final String database;
    private volatile CosmosContainer container;
    private static final ThreadLocal<ReportReservation> REPORT = new ThreadLocal<>();

    private static final class ReportReservation {
        String owner;
    }

    /** Server-owned synchronous report scope; never accepted from client headers or parameters. */
    public static <T> T forReport(java.util.function.Supplier<T> report) {
        if (REPORT.get() != null) throw new IllegalStateException("Nested AI report scope");
        REPORT.set(new ReportReservation());
        try { return report.get(); }
        finally { REPORT.remove(); }
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AiQuotaService(CosmosClientBuilder builder,
            @Value("${spring.cloud.azure.cosmos.database:${azure.spring.cosmos.database:}}") String database) {
        this.client = builder.buildClient();
        this.database = database;
    }

    AiQuotaService(CosmosContainer container) {
        this.client = null;
        this.database = null;
        this.container = container;
    }

    public static String userKey() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof OidcUser user))
            throw new AiPolicyException(HttpStatus.UNAUTHORIZED, "Please sign in again.");
        String tenant = user.getClaimAsString("tid");
        String objectId = user.getClaimAsString("oid");
        String identity;
        if (tenant != null && !tenant.isBlank() && objectId != null && !objectId.isBlank()) {
            identity = tenant + ":" + objectId;
        } else if (user.getIssuer() != null && user.getSubject() != null && !user.getSubject().isBlank()) {
            identity = user.getIssuer() + ":" + user.getSubject();
        } else {
            throw new AiPolicyException(HttpStatus.UNAUTHORIZED, "Your user identity could not be verified. Please sign in again.");
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private synchronized CosmosContainer container() {
        if (container == null) {
            var db = client.getDatabase(database);
            db.createContainerIfNotExists(new CosmosContainerProperties("AiDailyUsage", "/id")
                    .setDefaultTimeToLiveInSeconds(172800));
            container = db.getContainer("AiDailyUsage");
        }
        return container;
    }

    public Map<String, Object> usage() { return access(false); }
    public void reserve() {
        var report = REPORT.get();
        if (report == null) { access(true); return; }
        String owner = userKey();
        if (report.owner != null) {
            if (!report.owner.equals(owner))
                throw new AiPolicyException(HttpStatus.UNAUTHORIZED, "AI request identity changed. Please sign in again.");
            return;
        }
        access(true); // Charge once, immediately before the first AI call; failures still consume it.
        report.owner = owner;
    }

    private Map<String, Object> access(boolean reserve) {
        String user = userKey();
        var day = LocalDate.now(ZONE);
        String id = user + "-" + day;
        try {
            var store = container();
            for (int attempt = 0; attempt < 20; attempt++) {
                try {
                    var current = store.readItem(id, new PartitionKey(id), Map.class);
                    int used = ((Number) current.getItem().get("used")).intValue();
                    if (!reserve) return status(used, day);
                    if (used >= DAILY_LIMIT) throw new AiPolicyException(HttpStatus.TOO_MANY_REQUESTS,
                            "Daily AI limit reached (" + DAILY_LIMIT + " calls). Please try again after midnight IST.");
                    var next = new HashMap<String, Object>(current.getItem());
                    next.put("used", used + 1);
                    store.replaceItem(next, id, new PartitionKey(id),
                            new CosmosItemRequestOptions().setIfMatchETag(current.getETag()));
                    return status(used + 1, day);
                } catch (CosmosException e) {
                    if (e.getStatusCode() == 412 || e.getStatusCode() == 409) continue;
                    if (e.getStatusCode() != 404) throw e;
                    if (!reserve) return status(0, day);
                    try {
                        store.createItem(Map.of("id", id, "used", 1), new PartitionKey(id), new CosmosItemRequestOptions());
                        return status(1, day);
                    } catch (CosmosException conflict) {
                        if (conflict.getStatusCode() != 409) throw conflict;
                    }
                }
            }
        } catch (AiPolicyException e) { throw e; }
        catch (RuntimeException e) { /* Fail closed when durable storage is unavailable. */ }
        throw new AiPolicyException(HttpStatus.SERVICE_UNAVAILABLE, "AI usage could not be verified. Please try again later.");
    }

    static Map<String, Object> status(int used, LocalDate day) {
        return Map.of("limit", DAILY_LIMIT, "remaining", Math.max(0, DAILY_LIMIT - used),
                "resetsAt", day.plusDays(1).atStartOfDay(ZONE).toInstant().toString());
    }

    @Override public void close() { if (client != null) client.close(); }
}
