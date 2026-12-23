package dev.ohealth.bridge.miums;

import org.json.JSONException;
import org.json.JSONObject;

/** 淘宝闪购原生 Seedling（536899035）的决策信息、帧校验与单槽位路由。 */
final class TaobaoBusiness implements UmsBusiness {
    static final TaobaoBusiness INSTANCE = new TaobaoBusiness();
    private static final String SERVICE_ID = "536899035";
    private static final int CARD_TYPE = Integer.parseInt(SERVICE_ID);
    private static final String PACKAGE = "com.taobao.taobao";
    private static final String DEFAULT_PAGE = "pages/index";
    private static final Upk TAOBAO_UPK = new Upk(1000001L, SERVICE_ID + "_taobao.upk");

    private TaobaoBusiness() {}

    @Override public String serviceId() { return SERVICE_ID; }
    @Override public String instancePrefix() { return "taobao-"; }
    @Override public String domain() { return "taobao"; }
    @Override public String action() { return "pantanal.intent.taobao.TAOBAO_FLASH_SALE"; }
    @Override public boolean acceptsCardType(int type) { return type == CARD_TYPE; }
    @Override public String defaultVariant() { return DEFAULT_PAGE; }
    @Override public int instanceCount() { return 1; }
    @Override public long maxTtlMs() { return 1800000L; }

    @Override public Frame accept(String uiData) {
        if (uiData == null) throw new IllegalArgumentException("missing taobao UIData");
        try {
            JSONObject root = new JSONObject(uiData);
            JSONObject ui = root.getJSONObject("ui_data");
            JSONObject options = root.getJSONObject("options");
            String pageId = options.optString("pageId", "");
            String pkg = options.optString("dataSourcePkgName", "");
            if (ui.optString("title", "").trim().isEmpty()
                    || ui.optString("primaryInfo", "").trim().isEmpty()
                    || ui.optString("secondaryInfo", "").trim().isEmpty()
                    || !pageId.startsWith("pages/")
                    || !PACKAGE.equals(pkg)) {
                throw new IllegalArgumentException("invalid taobao frame");
            }
            boolean ended = ui.optBoolean("ended", false);
            return new Frame(ended ? 3000L : 1800000L, pageId, ended);
        } catch (JSONException e) {
            throw new IllegalArgumentException("invalid taobao UIData", e);
        }
    }

    @Override public Upk upk(String variant) {
        return TAOBAO_UPK;
    }
}
