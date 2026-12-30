package dev.ohealth.bridge.feed;

/**
 * Canonical constants for MiUMS Feed Protocol v1 (mirrored from MiUmsVerifier v0.3.2).
 *
 * <p>Pure Java 8 (zero Android imports) so this contract can be unit-tested on
 * a host JVM and stays byte-compatible with the producer.</p>
 */
public final class FeedProtocolV1 {

    public static final int PROTOCOL_VERSION = 1;

    // Exported read-only provider authority and URI space.
    public static final String AUTHORITY = "dev.miums.provider.feed";
    public static final String URI_BASE = "content://" + AUTHORITY;
    public static final String URI_SESSIONS = URI_BASE + "/sessions";
    public static final String URI_ASSET_PREFIX = URI_BASE + "/asset/";

    // Optional lightweight wake-up broadcast (no sensitive payload; seq only).
    public static final String ACTION_FEED_CHANGED = "dev.miums.provider.action.FEED_CHANGED";

    // ContentProvider.call() RPC methods.
    public static final String METHOD_GET_CAPABILITIES = "getCapabilities";
    public static final String METHOD_GET_EVENTS_SINCE = "getEventsSince";
    public static final String METHOD_LIST_ACTIVE_SESSIONS = "listActiveSessions";
    public static final String METHOD_GET_SESSION = "getSession";
    public static final String METHOD_PING = "ping";

    // Allowed consumer packages.
    public static final String CONSUMER_HEALTH_PKG = "com.heytap.health";
    public static final String CONSUMER_OHEALTH_BRIDGE_PKG = "dev.ohealth.bridge";

    // Allowed producer packages.
    public static final String PROVIDER_PKG_VERIFIER = "dev.miums.verifier";
    public static final String PROVIDER_PKG_PROD = "dev.miums.provider";

    // Consumer synthetic key prefix for joint orphan-card reconciliation.
    public static final String EXT_KEY_PREFIX = "ext:miums:";

    // Event types.
    public static final String EVENT_UPSERT = "UPSERT";
    public static final String EVENT_REMOVE = "REMOVE";
    public static final String EVENT_CLEAR_ALL = "CLEAR_ALL";

    // Source channels.
    public static final String CH_CH2_INTENT = "CH2_INTENT";
    public static final String CH_CH4_SHARED = "CH4_SHARED";
    public static final String CH_CH6_MIPUSH = "CH6_MIPUSH";
    public static final String CH_CH6_LOCAL_FOCUS = "CH6_LOCAL_FOCUS";
    public static final String CH_AMAP_HOOK = "AMAP_HOOK";

    // Modular template types.
    public static final String TPL_FOCUS_PROGRESS = "FOCUS_PROGRESS";
    public static final String TPL_FOCUS_ACCESS_CODE = "FOCUS_ACCESS_CODE";
    public static final String TPL_FOCUS_TRAVEL = "FOCUS_TRAVEL";
    public static final String TPL_NAVI_TURN = "NAVI_TURN";
    public static final String TPL_NAVI_TRANSIT = "NAVI_TRANSIT";
    public static final String TPL_FOCUS_GENERIC = "FOCUS_GENERIC";

    // Lifecycle states.
    public static final String STATE_ACTIVE = "ACTIVE";
    public static final String STATE_DELIVERED = "DELIVERED";
    public static final String STATE_TERMINAL = "TERMINAL";
    public static final String STATE_CANCELLED = "CANCELLED";

    // Session identity strategies.
    public static final String ID_ORDER = "orderId";
    public static final String ID_NOTIFY = "notifyId";
    public static final String ID_ENTITY = "entityId";
    public static final String ID_NOTIFICATION = "notificationId";
    public static final String ID_SINGLETON = "singleton_scene";

    // Asset slot names.
    public static final String ASSET_MAIN_ICON = "mainIcon";
    public static final String ASSET_PROGRESS_ICON = "progressIcon";
    public static final String ASSET_TURN_ICON = "turnIcon";
    public static final String ASSET_PRODUCT_IMAGE = "productImage";
    public static final String ASSET_APP_ICON = "appIcon";

    // Defaults and bounds.
    public static final long DEFAULT_TTL_NAVI_MS = 120_000L;
    public static final long DEFAULT_TTL_TRANSIT_MS = 600_000L;
    public static final long DEFAULT_TTL_DELIVERED_MS = 300_000L;
    public static final long DEFAULT_TTL_FOCUS_MS = 7_200_000L;
    public static final long DEFAULT_TTL_LONG_FOCUS_MS = 43_200_000L;
    public static final long DEFAULT_TTL_TERMINAL_MS = 5_000L;
    public static final long MIN_TTL_MS = 10_000L;
    public static final long MAX_TTL_MS = 43_200_000L;

    public static final int MAX_EVENT_LOG = 128;
    public static final int MAX_ACTIVE_SESSIONS = 64;
    public static final int MAX_RAW_FOCUS_PARAM_CHARS = 16_384;

    private FeedProtocolV1() {
    }

    public static String externalKeyFor(String sessionKey) {
        if (sessionKey == null || sessionKey.isEmpty()) {
            return "";
        }
        return sessionKey.startsWith(EXT_KEY_PREFIX) ? sessionKey : (EXT_KEY_PREFIX + sessionKey);
    }

    public static boolean isExternalKey(String key) {
        return key != null && key.startsWith(EXT_KEY_PREFIX);
    }

    public static boolean isAllowedProviderPackage(String pkg) {
        return PROVIDER_PKG_VERIFIER.equals(pkg) || PROVIDER_PKG_PROD.equals(pkg);
    }

    public static boolean isCh6Channel(String sourceChannel) {
        return CH_CH6_MIPUSH.equals(sourceChannel) || CH_CH6_LOCAL_FOCUS.equals(sourceChannel);
    }
}
