package dev.ohealth.bridge.miums;

import org.json.JSONException;
import org.json.JSONObject;

/** 百度公共交通导航卡（536879239）的决策信息、帧校验及 Lite 页面路由。 */
final class BaiduBusiness implements UmsBusiness {
    static final BaiduBusiness INSTANCE = new BaiduBusiness();
    private static final String SERVICE_ID = "536879239";
    private static final int CARD_TYPE = Integer.parseInt(SERVICE_ID);
    private static final String PACKAGE = "com.baidu.BaiduMap";
    private static final String DEFAULT_PAGE = "pages/walkAndBike";
    private static final long ACTIVE_TTL_MS = 1800000L;
    private static final Upk TRANSIT_UPK = new Upk(1000063L, SERVICE_ID + "_baidu_transit.upk", true);

    private BaiduBusiness() {}

    @Override public String serviceId() { return SERVICE_ID; }
    @Override public String instancePrefix() { return "baidu-"; }
    @Override public String domain() { return "navigation"; }
    @Override public String action() { return "pantanal.intent.navigation.SUPER_TRAVEL_NAVIGATION_V1"; }
    @Override public boolean acceptsCardType(int type) { return type == CARD_TYPE; }
    @Override public String defaultVariant() { return DEFAULT_PAGE; }
    @Override public long maxTtlMs() { return ACTIVE_TTL_MS; }
    @Override public String syncPackage() { return PACKAGE; }

    @Override public Frame accept(String uiData) {
        if (uiData == null) throw new IllegalArgumentException("missing baidu UIData");
        try {
            JSONObject root = new JSONObject(uiData);
            JSONObject ui = root.getJSONObject("ui_data");
            JSONObject options = root.getJSONObject("options");
            String pageId = options.optString("pageId", "");
            if (ui.optString("cardPrimaryInfo", "").trim().isEmpty()
                    || !pageId.startsWith("pages/")
                    || !PACKAGE.equals(options.optString("dataSourcePkgName", ""))) {
                throw new IllegalArgumentException("invalid baidu frame");
            }
            boolean ended = ui.optBoolean("ended", false);
            return new Frame(ended ? 3000L : ACTIVE_TTL_MS, pageId, ended);
        } catch (JSONException e) {
            throw new IllegalArgumentException("invalid baidu UIData", e);
        }
    }

    @Override public Upk upk(String variant) {
        return TRANSIT_UPK;
    }
}
