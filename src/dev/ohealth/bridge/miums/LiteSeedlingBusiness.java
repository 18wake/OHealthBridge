package dev.ohealth.bridge.miums;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Parameterized {@link UmsBusiness} for official signed OPPO WATCH Lite UPKs
 * extracted unmodified into {@code assets/miums/upk/}.
 */
final class LiteSeedlingBusiness implements UmsBusiness {
    static final LiteSeedlingBusiness MEITUAN = new LiteSeedlingBusiness(
            "536878029", "meituan-", "takeout",
            "pantanal.intent.takeout.MEITUAN_ORDER_PROGRESS",
            "pages/index2",
            new Upk(10026015L, "536878029_meituan_takeout.upk", true),
            new String[]{"com.sankuai.meituan", "com.sankuai.meituan.takeoutnew"},
            new String[]{"cardStatus", "title"});

    static final LiteSeedlingBusiness ELEME = new LiteSeedlingBusiness(
            "536878973", "eleme-", "takeout",
            "pantanal.intent.takeout.ELEME_ORDER_PROGRESS",
            "pages/index",
            new Upk(1001018L, "536878973_eleme_takeout.upk", true),
            new String[]{"me.ele"},
            new String[]{"fluidTitle", "title"});

    static final LiteSeedlingBusiness JD_TAKEOUT = new LiteSeedlingBusiness(
            "536878631", "jd-takeout-", "takeout",
            "pantanal.intent.takeout.JD_ORDER_PROGRESS",
            "pages/index",
            new Upk(1005015L, "536878631_jd_takeout.upk", true),
            new String[]{"com.jingdong.app.mall"},
            new String[]{"cardStatus", "title"});

    static final LiteSeedlingBusiness PUPU = new LiteSeedlingBusiness(
            "536878835", "pupu-", "takeout",
            "pantanal.intent.takeout.PUPU_ORDER_PROGRESS",
            "pages/index",
            new Upk(1007015L, "536878835_pupu_fresh.upk", true),
            new String[]{"com.pupumall.customer"},
            new String[]{"bigCardTitle", "title"});

    static final LiteSeedlingBusiness DIDI = new LiteSeedlingBusiness(
            "536879187", "didi-", "taxi",
            "pantanal.intent.taxi.DIDI_ORDER_PROGRESS",
            "pages/index",
            new Upk(1000005L, "536879187_didi_ride.upk", true),
            new String[]{"com.sdu.didi.psnger"},
            new String[]{"fluidTitle", "title"});

    static final LiteSeedlingBusiness AMAP_TAXI = new LiteSeedlingBusiness(
            "536879321", "amap-taxi-", "taxi",
            "pantanal.intent.taxi.AMAP_ORDER_PROGRESS",
            "pages/index",
            new Upk(1000002L, "536879321_amap_taxi.upk", true),
            new String[]{"com.autonavi.minimap"},
            new String[]{"fluid_pnael_title", "title"});

    static final LiteSeedlingBusiness HELLOBIKE = new LiteSeedlingBusiness(
            "536878855", "hellobike-", "bike",
            "pantanal.intent.bike.HELLOBIKE_RIDE",
            "pages/index",
            new Upk(1001018L, "536878855_hellobike.upk", true),
            new String[]{"com.jingyao.easybike"},
            new String[]{"title", "fluidLeftText"});

    static final LiteSeedlingBusiness TAOPIAOPAO = new LiteSeedlingBusiness(
            "536878360", "tpp-", "movie",
            "pantanal.intent.movie.TAOPIAOPAO_TICKET",
            "pages/index",
            new Upk(1004015L, "536878360_taopiaopiao_movie.upk", true),
            new String[]{"com.taobao.movie.android"},
            new String[]{"movieName", "title"});

    static final LiteSeedlingBusiness DAMAI = new LiteSeedlingBusiness(
            "536878300", "damai-", "ticket",
            "pantanal.intent.ticket.DAMAI_EVENT",
            "pages/index",
            new Upk(1000023L, "536878300_damai.upk", true),
            new String[]{"cn.damai"},
            new String[]{"name", "title"});

    private static final List<LiteSeedlingBusiness> ALL = Collections.unmodifiableList(Arrays.asList(
            MEITUAN, ELEME, JD_TAKEOUT, PUPU, DIDI, AMAP_TAXI, HELLOBIKE, TAOPIAOPAO, DAMAI));

    private final String serviceId;
    private final int cardType;
    private final String instancePrefix;
    private final String domain;
    private final String action;
    private final String defaultVariant;
    private final Upk upk;
    private final Set<String> allowedPackages;
    private final String[] titleKeys;

    private LiteSeedlingBusiness(String serviceId, String instancePrefix, String domain,
                                 String action, String defaultVariant, Upk upk,
                                 String[] allowedPackages, String[] titleKeys) {
        this.serviceId = serviceId;
        this.cardType = Integer.parseInt(serviceId);
        this.instancePrefix = instancePrefix;
        this.domain = domain;
        this.action = action;
        this.defaultVariant = defaultVariant;
        this.upk = upk;
        this.allowedPackages = Collections.unmodifiableSet(
                new HashSet<String>(Arrays.asList(allowedPackages)));
        this.titleKeys = titleKeys;
    }

    static List<LiteSeedlingBusiness> all() {
        return ALL;
    }

    @Override public String serviceId() { return serviceId; }
    @Override public String instancePrefix() { return instancePrefix; }
    @Override public String domain() { return domain; }
    @Override public String action() { return action; }
    @Override public boolean acceptsCardType(int type) { return type == cardType; }
    @Override public String defaultVariant() { return defaultVariant; }
    @Override public int instanceCount() { return 1; }
    @Override public long maxTtlMs() { return 1800000L; }

    @Override public Frame accept(String uiData) {
        if (uiData == null) {
            throw new IllegalArgumentException("missing UIData for " + serviceId);
        }
        try {
            JSONObject root = new JSONObject(uiData);
            JSONObject ui = root.getJSONObject("ui_data");
            JSONObject options = root.getJSONObject("options");
            String pageId = options.optString("pageId", "");
            String pkg = options.optString("dataSourcePkgName", "");
            if (!pageId.startsWith("pages/") || !allowedPackages.contains(pkg)) {
                throw new IllegalArgumentException("invalid options for " + serviceId);
            }
            boolean hasTitle = false;
            for (String key : titleKeys) {
                if (!ui.optString(key, "").trim().isEmpty()) {
                    hasTitle = true;
                    break;
                }
            }
            if (!hasTitle) {
                throw new IllegalArgumentException("missing title for " + serviceId);
            }
            boolean ended = ui.optBoolean("ended", false);
            return new Frame(ended ? 3000L : 1800000L, pageId, ended);
        } catch (JSONException e) {
            throw new IllegalArgumentException("invalid UIData for " + serviceId, e);
        }
    }

    @Override public Upk upk(String variant) {
        return upk;
    }
}
