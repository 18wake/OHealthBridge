package dev.ohealth.bridge.miums;

import org.json.JSONException;
import org.json.JSONObject;

/** 12306 / 火车高铁官方模板（536877079）的决策信息、帧校验与单槽位路由。 */
final class TrainBusiness implements UmsBusiness {
    static final TrainBusiness INSTANCE = new TrainBusiness();
    private static final String SERVICE_ID = "536877079";
    private static final int CARD_TYPE = Integer.parseInt(SERVICE_ID);
    private static final String DEFAULT_PAGE = "pages/index";
    private static final Upk TRAIN_UPK = new Upk(10000011L, SERVICE_ID + "_train_12306.upk", true);

    private TrainBusiness() {}

    @Override public String serviceId() { return SERVICE_ID; }
    @Override public String instancePrefix() { return "train-"; }
    @Override public String domain() { return "train"; }
    @Override public String action() { return "pantanal.intent.train.TRAIN_REMINDER_12306"; }
    @Override public boolean acceptsCardType(int type) { return type == CARD_TYPE; }
    @Override public String defaultVariant() { return DEFAULT_PAGE; }
    @Override public int instanceCount() { return 1; }
    @Override public long maxTtlMs() { return 1800000L; }

    @Override public Frame accept(String uiData) {
        if (uiData == null) throw new IllegalArgumentException("missing train UIData");
        try {
            JSONObject root = new JSONObject(uiData);
            JSONObject ui = root.getJSONObject("ui_data");
            JSONObject options = root.getJSONObject("options");
            String pageId = options.optString("pageId", "");
            String pkg = options.optString("dataSourcePkgName", "");
            if (ui.optString("title", "").trim().isEmpty()
                    || pkg.trim().isEmpty()
                    || !pageId.startsWith("pages/")) {
                throw new IllegalArgumentException("invalid train frame");
            }
            boolean ended = ui.optBoolean("ended", false);
            return new Frame(ended ? 3000L : 1800000L, pageId, ended);
        } catch (JSONException e) {
            throw new IllegalArgumentException("invalid train UIData", e);
        }
    }

    @Override public Upk upk(String variant) {
        return TRAIN_UPK;
    }
}
