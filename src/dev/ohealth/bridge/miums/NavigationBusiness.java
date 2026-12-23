package dev.ohealth.bridge.miums;

import org.json.JSONException;
import org.json.JSONObject;

/** 高德导航的决策信息、帧校验及 Standard / Lite 模板选择。 */
final class NavigationBusiness implements UmsBusiness {
    static final NavigationBusiness INSTANCE = new NavigationBusiness();
    private static final String SERVICE_ID = "536879184";
    private static final int CARD_TYPE = Integer.parseInt(SERVICE_ID);
    private static final String PACKAGE = "com.autonavi.minimap";
    private static final Upk STANDARD = new Upk(1000004L, SERVICE_ID + "_standard_custom.upk");
    private static final Upk TRANSIT = new Upk(1000010L, SERVICE_ID + "_transit_lite.upk", true);

    private NavigationBusiness() {}

    @Override public String serviceId() { return SERVICE_ID; }
    @Override public String instancePrefix() { return "nav-"; }
    @Override public String domain() { return "navigation"; }
    @Override public String action() { return "pantanal.intent.prompt.NAVIGATION_PROMPT_V6"; }
    @Override public boolean acceptsCardType(int type) { return type == CARD_TYPE; }
    @Override public String defaultVariant() { return "standard"; }
    @Override public long maxTtlMs() { return ttlMs(false); }

    static long ttlMs(boolean ended) {
        return ended ? 3000L : 120000L;
    }

    static boolean isTransit(JSONObject ui) {
        return ui.optInt("mode", 0) == 103;
    }

    static boolean isNavigationSource(JSONObject options) {
        return options == null || PACKAGE.equals(options.optString("dataSourcePkgName", PACKAGE));
    }

    @Override public Frame accept(String uiData) {
        if (uiData == null) throw new IllegalArgumentException("missing UIData");
        try {
            JSONObject root = new JSONObject(uiData);
            JSONObject ui = root.getJSONObject("ui_data");
            JSONObject options = root.getJSONObject("options");
            if (ui.optString("primaryInfo", "").trim().isEmpty()
                    || !"pages/index".equals(options.optString("pageId"))
                    || !isNavigationSource(options)) {
                throw new IllegalArgumentException("invalid navigation frame");
            }
            boolean ended = ui.optBoolean("ended");
            return new Frame(ttlMs(ended), isTransit(ui) ? "transit" : defaultVariant(), ended);
        } catch (JSONException e) {
            throw new IllegalArgumentException("invalid navigation UIData", e);
        }
    }

    @Override public Upk upk(String variant) {
        if ("standard".equals(variant)) return STANDARD;
        if ("transit".equals(variant)) return TRANSIT;
        throw new IllegalArgumentException("unknown navigation variant");
    }
}
