package dev.ohealth.bridge.miums;

import org.json.JSONException;
import org.json.JSONObject;

/** 淘宝闪购官方 Lite UPK（536878642 / 淘宝闪购履约卡 1.4.17）的决策信息、帧校验与单槽位路由。 */
final class TaobaoBusiness implements UmsBusiness {
    static final TaobaoBusiness INSTANCE = new TaobaoBusiness();
    private static final String SERVICE_ID = "536878642";
    private static final int CARD_TYPE = Integer.parseInt(SERVICE_ID);
    private static final String PACKAGE = "com.taobao.taobao";
    private static final String DEFAULT_PAGE = "pages/index";
    private static final Upk TAOBAO_UPK =
            new Upk(1004017L, SERVICE_ID + "_taobao_flash.upk", true);

    private TaobaoBusiness() {}

    @Override public String serviceId() { return SERVICE_ID; }
    @Override public String instancePrefix() { return "taobao-"; }
    @Override public String domain() { return "takeout"; }
    @Override public String action() { return "pantanal.intent.takeout.VIEW_ORDER_PROGRESS_V3"; }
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
            String fluidTitle = ui.optString("fluidTitle", "").trim();
            String title = ui.optString("title", "").trim();
            if ((fluidTitle.isEmpty() && title.isEmpty())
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
