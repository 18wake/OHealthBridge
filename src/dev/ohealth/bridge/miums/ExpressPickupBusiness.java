package dev.ohealth.bridge.miums;

import org.json.JSONException;
import org.json.JSONObject;

/** 快递取件码自建 Standard 模板（536878933）的决策信息、帧校验与多实例路由（最多 4 张同时展示）。 */
final class ExpressPickupBusiness implements UmsBusiness {
    static final ExpressPickupBusiness INSTANCE = new ExpressPickupBusiness();
    private static final String SERVICE_ID = "536878933";
    private static final int CARD_TYPE = Integer.parseInt(SERVICE_ID);
    private static final String DATA_SOURCE_PKG = "com.heytap.health:express";
    private static final String DEFAULT_PAGE = "pages/index";
    private static final Upk EXPRESS_UPK =
            new Upk(1000100L, SERVICE_ID + "_express_pickup_standard.upk");

    private ExpressPickupBusiness() {}

    @Override public String serviceId() { return SERVICE_ID; }
    @Override public String instancePrefix() { return "express-pickup-"; }
    @Override public String domain() { return "delivery"; }
    @Override public String action() { return "pantanal.intent.delivery.FLUID_v3"; }
    @Override public boolean acceptsCardType(int type) { return type == CARD_TYPE; }
    @Override public String defaultVariant() { return DEFAULT_PAGE; }
    @Override public int instanceCount() { return 4; }
    @Override public long maxTtlMs() { return 1800000L; }

    @Override public Frame accept(String uiData) {
        if (uiData == null) throw new IllegalArgumentException("missing express pickup UIData");
        try {
            JSONObject root = new JSONObject(uiData);
            JSONObject ui = root.getJSONObject("ui_data");
            JSONObject options = root.getJSONObject("options");
            String pageId = options.optString("pageId", "");
            String pkg = options.optString("dataSourcePkgName", "");
            if (ui.optString("title", "").trim().isEmpty()
                    || ui.optString("primaryInfo", "").trim().isEmpty()
                    || ui.optString("secondaryInfo", "").trim().isEmpty()
                    || !DATA_SOURCE_PKG.equals(pkg)
                    || !pageId.startsWith("pages/")) {
                throw new IllegalArgumentException("invalid express pickup frame");
            }
            boolean ended = ui.optBoolean("ended", false);
            return new Frame(ended ? 3000L : 1800000L, pageId, ended);
        } catch (JSONException e) {
            throw new IllegalArgumentException("invalid express pickup UIData", e);
        }
    }

    @Override public Upk upk(String variant) {
        return EXPRESS_UPK;
    }
}
