package dev.ohealth.bridge.miums;

import org.json.JSONException;
import org.json.JSONObject;

/** 航班出行官方模板（536872751）的决策信息、帧校验与单槽位路由。 */
final class FlightBusiness implements UmsBusiness {
    static final FlightBusiness INSTANCE = new FlightBusiness();
    private static final String SERVICE_ID = "536872751";
    private static final int CARD_TYPE = Integer.parseInt(SERVICE_ID);
    private static final String DEFAULT_PAGE = "pages/index";
    private static final Upk FLIGHT_UPK = new Upk(1000008L, SERVICE_ID + "_flight.upk", true);

    private FlightBusiness() {}

    @Override public String serviceId() { return SERVICE_ID; }
    @Override public String instancePrefix() { return "flight-"; }
    @Override public String domain() { return "flight"; }
    @Override public String action() { return "pantanal.intent.flight.FLIGHT_REMINDER_CASE_1_COPY"; }
    @Override public boolean acceptsCardType(int type) { return type == CARD_TYPE; }
    @Override public String defaultVariant() { return DEFAULT_PAGE; }
    @Override public int instanceCount() { return 1; }
    @Override public long maxTtlMs() { return 1800000L; }

    @Override public Frame accept(String uiData) {
        if (uiData == null) throw new IllegalArgumentException("missing flight UIData");
        try {
            JSONObject root = new JSONObject(uiData);
            JSONObject ui = root.getJSONObject("ui_data");
            JSONObject options = root.getJSONObject("options");
            String pageId = options.optString("pageId", "");
            String pkg = options.optString("dataSourcePkgName", "");
            if (ui.optString("title", "").trim().isEmpty()
                    || pkg.trim().isEmpty()
                    || !pageId.startsWith("pages/")) {
                throw new IllegalArgumentException("invalid flight frame");
            }
            boolean ended = ui.optBoolean("ended", false);
            return new Frame(ended ? 3000L : 1800000L, pageId, ended);
        } catch (JSONException e) {
            throw new IllegalArgumentException("invalid flight UIData", e);
        }
    }

    @Override public Upk upk(String variant) {
        return FLIGHT_UPK;
    }
}
