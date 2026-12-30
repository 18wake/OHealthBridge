package dev.ohealth.bridge.feed;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable modular envelope DTO for MiUMS Feed Protocol v1 (mirrored from MiUmsVerifier v0.3.2).
 *
 * <p>Pure Java 8 (zero Android imports). Safe to round-trip between producer and
 * consumer via {@link #toJson()} and {@link #fromJson(JSONObject)}.</p>
 */
public final class FeedEnvelope {

    public static final class Lifecycle {
        public final String state;
        public final String sequence;
        public final long postTimeMs;
        public final long updatedAtMs;
        public final long ttlMs;

        public Lifecycle(String state, String sequence, long postTimeMs, long updatedAtMs, long ttlMs) {
            this.state = safe(state, FeedProtocolV1.STATE_ACTIVE);
            this.sequence = safe(sequence, "");
            this.postTimeMs = postTimeMs;
            this.updatedAtMs = updatedAtMs;
            this.ttlMs = ttlMs;
        }

        public boolean isExpiredAt(long nowMs) {
            return ttlMs > 0L && updatedAtMs > 0L && nowMs > updatedAtMs + ttlMs;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("state", state);
                if (!sequence.isEmpty()) {
                    obj.put("sequence", sequence);
                }
                obj.put("postTimeMs", postTimeMs);
                obj.put("updatedAtMs", updatedAtMs);
                obj.put("ttlMs", ttlMs);
            } catch (JSONException ignored) {
            }
            return obj;
        }

        public static Lifecycle fromJson(JSONObject obj) {
            if (obj == null) {
                return new Lifecycle(FeedProtocolV1.STATE_ACTIVE, "", 0L, 0L,
                        FeedProtocolV1.DEFAULT_TTL_FOCUS_MS);
            }
            return new Lifecycle(
                    optStr(obj, "state", FeedProtocolV1.STATE_ACTIVE),
                    optStr(obj, "sequence", ""),
                    obj.optLong("postTimeMs", 0L),
                    obj.optLong("updatedAtMs", 0L),
                    obj.optLong("ttlMs", FeedProtocolV1.DEFAULT_TTL_FOCUS_MS)
            );
        }
    }

    public static final class DedupHint {
        public final int notificationId;
        public final String orderId;
        public final String notifyId;
        public final String entityId;
        public final String intentName;
        public final String postOwner;
        public final boolean nativePostedToTarget;

        public DedupHint(int notificationId, String orderId, String notifyId, String entityId,
                         String intentName, String postOwner, boolean nativePostedToTarget) {
            this.notificationId = notificationId;
            this.orderId = safe(orderId, "");
            this.notifyId = safe(notifyId, "");
            this.entityId = safe(entityId, "");
            this.intentName = safe(intentName, "");
            this.postOwner = safe(postOwner, "");
            this.nativePostedToTarget = nativePostedToTarget;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                if (notificationId != 0) {
                    obj.put("notificationId", notificationId);
                }
                if (!orderId.isEmpty()) {
                    obj.put("orderId", orderId);
                }
                if (!notifyId.isEmpty()) {
                    obj.put("notifyId", notifyId);
                }
                if (!entityId.isEmpty()) {
                    obj.put("entityId", entityId);
                }
                if (!intentName.isEmpty()) {
                    obj.put("intentName", intentName);
                }
                if (!postOwner.isEmpty()) {
                    obj.put("postOwner", postOwner);
                }
                obj.put("nativePostedToTarget", nativePostedToTarget);
            } catch (JSONException ignored) {
            }
            return obj;
        }

        public static DedupHint fromJson(JSONObject obj) {
            if (obj == null) {
                return new DedupHint(0, "", "", "", "", "", false);
            }
            return new DedupHint(
                    obj.optInt("notificationId", 0),
                    optStr(obj, "orderId", ""),
                    optStr(obj, "notifyId", ""),
                    optStr(obj, "entityId", ""),
                    optStr(obj, "intentName", ""),
                    optStr(obj, "postOwner", ""),
                    obj.optBoolean("nativePostedToTarget", false)
            );
        }
    }

    public static final class AssetRef {
        public final String hash;
        public final String mime;
        public final int width;
        public final int height;
        public final int byteCount;
        public final String uri;
        public final String sanitizedUrl;

        public AssetRef(String hash, String mime, int width, int height,
                        int byteCount, String uri, String sanitizedUrl) {
            this.hash = safe(hash, "");
            this.mime = safe(mime, "");
            this.width = width;
            this.height = height;
            this.byteCount = byteCount;
            this.uri = safe(uri, "");
            this.sanitizedUrl = safe(sanitizedUrl, "");
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                if (!hash.isEmpty()) {
                    obj.put("hash", hash);
                }
                if (!mime.isEmpty()) {
                    obj.put("mime", mime);
                }
                if (width > 0) {
                    obj.put("w", width);
                }
                if (height > 0) {
                    obj.put("h", height);
                }
                if (byteCount > 0) {
                    obj.put("bytes", byteCount);
                }
                if (!uri.isEmpty()) {
                    obj.put("uri", uri);
                }
                if (!sanitizedUrl.isEmpty()) {
                    obj.put("sanitizedUrl", sanitizedUrl);
                }
            } catch (JSONException ignored) {
            }
            return obj;
        }

        public static AssetRef fromJson(JSONObject obj) {
            if (obj == null) {
                return null;
            }
            return new AssetRef(
                    optStr(obj, "hash", ""),
                    optStr(obj, "mime", ""),
                    obj.optInt("w", 0),
                    obj.optInt("h", 0),
                    obj.optInt("bytes", 0),
                    optStr(obj, "uri", ""),
                    optStr(obj, "sanitizedUrl", "")
            );
        }
    }

    public final int protocolVersion;
    public final long eventSeq;
    public final String eventType;
    public final String sourceChannel;
    public final String hostPkg;
    public final String effectivePkg;
    public final String sessionKey;
    public final String idStrategy;
    public final String templateType;
    public final String serviceIdHint;
    public final Lifecycle lifecycle;
    public final DedupHint dedupHint;
    public final JSONObject payload;
    public final Map<String, AssetRef> assets;
    public final String summary;

    public FeedEnvelope(int protocolVersion,
                        long eventSeq,
                        String eventType,
                        String sourceChannel,
                        String hostPkg,
                        String effectivePkg,
                        String sessionKey,
                        String idStrategy,
                        String templateType,
                        String serviceIdHint,
                        Lifecycle lifecycle,
                        DedupHint dedupHint,
                        JSONObject payload,
                        Map<String, AssetRef> assets,
                        String summary) {
        this.protocolVersion = protocolVersion;
        this.eventSeq = eventSeq;
        this.eventType = safe(eventType, FeedProtocolV1.EVENT_UPSERT);
        this.sourceChannel = safe(sourceChannel, "");
        this.hostPkg = safe(hostPkg, "");
        this.effectivePkg = safe(effectivePkg, "");
        this.sessionKey = safe(sessionKey, "");
        this.idStrategy = safe(idStrategy, "");
        this.templateType = safe(templateType, FeedProtocolV1.TPL_FOCUS_GENERIC);
        this.serviceIdHint = safe(serviceIdHint, "");
        this.lifecycle = lifecycle != null
                ? lifecycle
                : new Lifecycle(FeedProtocolV1.STATE_ACTIVE, "", 0L, 0L,
                        FeedProtocolV1.DEFAULT_TTL_FOCUS_MS);
        this.dedupHint = dedupHint != null
                ? dedupHint
                : new DedupHint(0, "", "", "", "", "", false);
        this.payload = cloneJson(payload);
        if (assets == null || assets.isEmpty()) {
            this.assets = Collections.emptyMap();
        } else {
            this.assets = Collections.unmodifiableMap(new LinkedHashMap<String, AssetRef>(assets));
        }
        this.summary = safe(summary, "");
    }

    public FeedEnvelope withEventSeq(long seq) {
        return new FeedEnvelope(protocolVersion, seq, eventType, sourceChannel, hostPkg,
                effectivePkg, sessionKey, idStrategy, templateType, serviceIdHint,
                lifecycle, dedupHint, payload, assets, summary);
    }

    public FeedEnvelope withCarriedAsset(String slot, AssetRef ref) {
        if (slot == null || slot.isEmpty() || ref == null) {
            return this;
        }
        Map<String, AssetRef> merged = new LinkedHashMap<String, AssetRef>(assets);
        merged.put(slot, ref);
        return new FeedEnvelope(protocolVersion, eventSeq, eventType, sourceChannel, hostPkg,
                effectivePkg, sessionKey, idStrategy, templateType, serviceIdHint,
                lifecycle, dedupHint, payload, merged, summary);
    }

    public FeedEnvelope withPreservedPostTime(long originalPostTimeMs) {
        if (originalPostTimeMs <= 0L
                || (lifecycle.postTimeMs > 0L && originalPostTimeMs >= lifecycle.postTimeMs)) {
            return this;
        }
        Lifecycle nextLifecycle = new Lifecycle(
                lifecycle.state,
                lifecycle.sequence,
                originalPostTimeMs,
                lifecycle.updatedAtMs,
                lifecycle.ttlMs
        );
        return new FeedEnvelope(protocolVersion, eventSeq, eventType, sourceChannel, hostPkg,
                effectivePkg, sessionKey, idStrategy, templateType, serviceIdHint,
                nextLifecycle, dedupHint, payload, assets, summary);
    }

    public FeedEnvelope asRemoved(long nowMs, String reason) {
        Lifecycle nextLifecycle = new Lifecycle(
                FeedProtocolV1.STATE_CANCELLED,
                lifecycle.sequence,
                lifecycle.postTimeMs,
                nowMs,
                0L
        );
        JSONObject nextPayload = new JSONObject();
        try {
            if (reason != null && !reason.isEmpty()) {
                nextPayload.put("reason", reason);
            }
        } catch (JSONException ignored) {
        }
        String nextSummary = (reason == null || reason.isEmpty()) ? "removed" : ("removed: " + reason);
        return new FeedEnvelope(
                protocolVersion,
                0L,
                FeedProtocolV1.EVENT_REMOVE,
                sourceChannel,
                hostPkg,
                effectivePkg,
                sessionKey,
                idStrategy,
                templateType,
                serviceIdHint,
                nextLifecycle,
                dedupHint,
                nextPayload,
                Collections.<String, AssetRef>emptyMap(),
                nextSummary
        );
    }

    public JSONObject payloadCopy() {
        return cloneJson(payload);
    }

    public JSONObject toJson() {
        JSONObject obj = new JSONObject();
        try {
            obj.put("protocolVersion", protocolVersion);
            obj.put("eventSeq", eventSeq);
            obj.put("eventType", eventType);
            obj.put("sourceChannel", sourceChannel);
            obj.put("hostPkg", hostPkg);
            obj.put("effectivePkg", effectivePkg);
            obj.put("sessionKey", sessionKey);
            obj.put("idStrategy", idStrategy);
            obj.put("templateType", templateType);
            if (!serviceIdHint.isEmpty()) {
                obj.put("serviceIdHint", serviceIdHint);
            }
            obj.put("lifecycle", lifecycle.toJson());
            obj.put("dedupHint", dedupHint.toJson());
            obj.put("payload", cloneJson(payload));
            JSONObject assetsObj = new JSONObject();
            for (Map.Entry<String, AssetRef> e : assets.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    assetsObj.put(e.getKey(), e.getValue().toJson());
                }
            }
            obj.put("assets", assetsObj);
            if (!summary.isEmpty()) {
                obj.put("summary", summary);
            }
        } catch (JSONException ignored) {
        }
        return obj;
    }

    public static FeedEnvelope fromJson(JSONObject obj) {
        if (obj == null) {
            return null;
        }
        Map<String, AssetRef> assets = new LinkedHashMap<String, AssetRef>();
        JSONObject assetsObj = obj.optJSONObject("assets");
        if (assetsObj != null) {
            Iterator<String> it = assetsObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                AssetRef ref = AssetRef.fromJson(assetsObj.optJSONObject(k));
                if (k != null && !k.isEmpty() && ref != null) {
                    assets.put(k, ref);
                }
            }
        }
        return new FeedEnvelope(
                obj.optInt("protocolVersion", FeedProtocolV1.PROTOCOL_VERSION),
                obj.optLong("eventSeq", 0L),
                optStr(obj, "eventType", FeedProtocolV1.EVENT_UPSERT),
                optStr(obj, "sourceChannel", ""),
                optStr(obj, "hostPkg", ""),
                optStr(obj, "effectivePkg", ""),
                optStr(obj, "sessionKey", ""),
                optStr(obj, "idStrategy", ""),
                optStr(obj, "templateType", FeedProtocolV1.TPL_FOCUS_GENERIC),
                optStr(obj, "serviceIdHint", ""),
                Lifecycle.fromJson(obj.optJSONObject("lifecycle")),
                DedupHint.fromJson(obj.optJSONObject("dedupHint")),
                obj.optJSONObject("payload"),
                assets,
                optStr(obj, "summary", "")
        );
    }

    /** Null-safe string lookup that treats JSON null consistently across JDK org.json and Android. */
    public static String optStr(JSONObject obj, String key, String fallback) {
        if (obj == null || key == null || !obj.has(key) || obj.isNull(key)) {
            return fallback;
        }
        String v = obj.optString(key, fallback);
        return v == null ? fallback : v;
    }

    private static String safe(String s, String fallback) {
        return s == null ? fallback : s;
    }

    private static JSONObject cloneJson(JSONObject src) {
        if (src == null) {
            return new JSONObject();
        }
        try {
            return new JSONObject(src.toString());
        } catch (JSONException ignored) {
            return new JSONObject();
        }
    }
}
