package dev.ohealth.bridge.miums;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 通用兼容流体云卡片自建 Standard 模板（536878999），4 槽位并发。
 * 在 {@code nativeSeedling} 开启时承接未进入专属官方 UPK 的焦点通知，
 * 统一纳入 MiUMS 订阅账本、重启孤儿卡清理与 10 分钟保活对账。
 */
final class CompatFluidBusiness implements UmsBusiness {
    static final CompatFluidBusiness INSTANCE = new CompatFluidBusiness();
    private static final String SERVICE_ID = "536878999";
    private static final int CARD_TYPE = Integer.parseInt(SERVICE_ID);
    private static final String DATA_SOURCE_PKG = "com.heytap.health:pickup";
    private static final String DEFAULT_PAGE = "pages/index";
    private static final Upk COMPAT_UPK =
            new Upk(1000100L, SERVICE_ID + "_compat_fluid_standard.upk");

    private CompatFluidBusiness() {}

    @Override public String serviceId() { return SERVICE_ID; }
    @Override public String instancePrefix() { return "compat-fluid-"; }
    @Override public String domain() { return "common"; }
    @Override public String action() { return "pantanal.intent.common.COMPAT_FLUID_V1"; }
    @Override public boolean acceptsCardType(int type) { return type == CARD_TYPE; }
    @Override public String defaultVariant() { return DEFAULT_PAGE; }
    @Override public int instanceCount() { return 4; }
    @Override public long maxTtlMs() { return 1800000L; }

    @Override public Frame accept(String uiData) {
        if (uiData == null) throw new IllegalArgumentException("missing compat fluid UIData");
        try {
            JSONObject root = new JSONObject(uiData);
            JSONObject ui = root.getJSONObject("ui_data");
            JSONObject options = root.getJSONObject("options");
            String pageId = options.optString("pageId", "");
            String pkg = options.optString("dataSourcePkgName", "");
            if (ui.optString("primaryInfo", "").trim().isEmpty()
                    || !DATA_SOURCE_PKG.equals(pkg)
                    || !pageId.startsWith("pages/")) {
                throw new IllegalArgumentException("invalid compat fluid frame");
            }
            boolean ended = ui.optBoolean("ended", false);
            return new Frame(ended ? 3000L : 1800000L, pageId, ended);
        } catch (JSONException e) {
            throw new IllegalArgumentException("invalid compat fluid UIData", e);
        }
    }

    @Override public Upk upk(String variant) {
        return COMPAT_UPK;
    }
}
