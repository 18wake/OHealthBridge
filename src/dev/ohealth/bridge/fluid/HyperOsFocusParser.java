/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 小米澎湃 OS（HyperOS）焦点通知（{@code miui.focus.param} + {@code miui.focus.pics}）解析器。
 *
 * <p>在小米 HyperOS 手机上，百度地图、高德地图、美团、饿了么、滴滴、12306、航旅纵横、
 * 菜鸟、瑞幸等主流应用都会把完整的实时结构化数据（精确进度百分比、转向/骑手/车辆图标、
 * 剩余距离与时间、车牌/取餐码高亮、超级岛短文案）直接写进通知的 {@code extras}：
 * <ul>
 *   <li>{@code miui.focus.param}：JSON 字符串（v2 结构位于 {@code param_v2}，兼顾 v1 扁平字段）</li>
 *   <li>{@code miui.focus.pics}：子 {@code Bundle}，按 key 存放 {@link Icon} / {@link Bitmap}</li>
 * </ul>
 *
 * <p>本类把这份官方焦点通知数据无损提取为 {@link FocusData}，直接驱动手表端的原生流体云模板
 * （包括真实推进的 2/3 段进度条与官方转向/骑手图标），无需额外 Hook 第三方应用。
 */
final class HyperOsFocusParser {

    private static final String TAG = "OHealthBridge.Fluid";

    private static final String KEY_FOCUS_PARAM = "miui.focus.param";
    private static final String KEY_FOCUS_PARAM_CUSTOM = "miui.focus.param.custom";
    private static final String KEY_FOCUS_PICS = "miui.focus.pics";
    private static final String KEY_FOCUS_TICKER = "miui.focus.ticker";
    private static final String KEY_FOCUS_PIC_TICKER = "miui.focus.pic_ticker";

    /** HyperOS 焦点通知自定义 RemoteViews 键（按信息量从大到小排序）。 */
    static final String[] FOCUS_RV_KEYS = {
            "miui.focus.rv.island.expand",
            "miui.focus.rv",
            "miui.focus.rvNight",
            "miui.focus.rvBar",
            "miui.focus.rv.tiny",
            "miui.focus.rvAod",
    };

    private HyperOsFocusParser() {
    }

    static final class FocusData {
        boolean cancelled;
        /** 主标题（如 "23米后左转" / "骑手配送中" / "京A·D12345"）。 */
        String title = "";
        /** 主副标题（如百度打车 {@code baseInfo.subTitle} 中的车型 "白·东风风神E70"）。 */
        String subTitle = "";
        /** 主正文（如 "到马路斜对面" / "预计12:35送达"）。 */
        String content = "";
        /** 补充副文（如 "剩余2km，约9分钟"）。 */
        String subContent = "";
        /** 顶层 v1 描述文案（如美团外卖焦点通知中的运输状态 desc1）。 */
        String desc1 = "";
        /** 高亮主文本（如取餐码 / 车牌 / 剩余分钟）。 */
        String highlightTitle = "";
        /** 高亮副文本。 */
        String highlightContent = "";
        /** 超级岛 / ticker 短文案（适合直接放手表桌面指示窗 B 槽位）。 */
        String islandText = "";
        /** 超级岛大岛左侧短标题（如淘宝闪购「商家接单」「骑士接单」「骑士到店」「正在配送」）。 */
        String islandLeftText = "";
        /** 超级岛大岛右侧文案（如淘宝闪购「17:01送达」「待接单」「已送达」）。 */
        String islandRightText = "";
        /** 超级岛图标资源键（如 {@code "queue"}）。 */
        String islandPicKey = "";
        /** 场景/业务标识（如 "foodDelivery" / "food_delivery"）。 */
        String scene = "";
        String business = "";
        /** 焦点通知原生进度百分比（0..100）；-1 表示本条通知不带进度条。 */
        int progress = -1;
        /** 超级岛自动超时秒数（0 表示未指定）。 */
        int islandTimeoutSec = 0;
        /** 多段进度节点数（2 / 3 / 4）；0 表示未指定。 */
        int progressPoints = 0;
        /** 进度条主题色 ARGB；0 表示未指定。 */
        int progressColor = 0;
        /** 焦点通知主图 PNG（转向箭头 / 商家或应用图标）。 */
        byte[] mainIconPng;
        /** 焦点通知进度条滑块图 PNG（骑行/步行/汽车/骑手官方图标，对应手表 D12）。 */
        byte[] progressIconPng;
        /** 从 {@code miui.focus.rv*} 自定义 RemoteViews 提取的全部可见文本（按界面顺序）。 */
        final List<String> rvTexts = new ArrayList<>();
        /** 从 {@code miui.focus.rv*} 提取的 控件名 -> 文本 映射。 */
        final Map<String, String> rvViews = new LinkedHashMap<>();
        /** 从 {@code miui.focus.pics} / JSON 键名识别的品牌名（如 "蜜雪冰城"）。 */
        String brandName = "";
        /** 从 {@code miui.focus.rv*} 提取的原始分辨率商品图 PNG（供 {@code D19} WebP 分片使用）。 */
        byte[] productRawPng;

        int contentFingerprint() {
            return Objects.hash(title, subTitle, content, subContent, desc1, highlightTitle,
                    highlightContent, islandText, islandLeftText, islandRightText, islandPicKey, scene, business,
                    progress, progressPoints, progressColor, islandTimeoutSec, brandName, rvTexts, rvViews,
                    Arrays.hashCode(mainIconPng), Arrays.hashCode(progressIconPng), Arrays.hashCode(productRawPng));
        }

        boolean isQueueIsland() {
            return "queue".equalsIgnoreCase(islandPicKey);
        }

        boolean isMemoryBusiness() {
            return "memory".equalsIgnoreCase(business);
        }

        boolean isMemoryLockerIsland() {
            return "locker".equalsIgnoreCase(islandPicKey);
        }

        boolean isMemoryMealIsland() {
            return "drink".equalsIgnoreCase(islandPicKey)
                    || "food".equalsIgnoreCase(islandPicKey);
        }

        boolean isMemoryDeliveryIsland() {
            if ("pickup_code".equalsIgnoreCase(islandPicKey)) {
                return true;
            }
            if (!isMemoryBusiness() || islandPicKey == null || islandPicKey.isEmpty()) {
                return false;
            }
            String key = islandPicKey.toLowerCase(java.util.Locale.US);
            if (!key.startsWith("ic_logo_")) {
                return false;
            }
            String[] couriers = {
                    "sf-express", "sfexpress", "zto", "yto", "sto",
                    "yd", "yunda", "jt", "jdl", "jdlogistics",
                    "ems", "post", "11183", "youzheng", "cainiao",
                    "deppon", "zhaijisong"
            };
            for (String courier : couriers) {
                if (key.contains(courier)) {
                    return true;
                }
            }
            return false;
        }

        boolean isMemoryCalendarIsland() {
            return "calendar".equalsIgnoreCase(islandPicKey);
        }

        boolean isMemoryCodeIsland() {
            return isQueueIsland() || isMemoryLockerIsland()
                    || isMemoryMealIsland() || isMemoryDeliveryIsland();
        }

        boolean hasText() {
            return !title.isEmpty() || !content.isEmpty() || !highlightTitle.isEmpty() || !rvTexts.isEmpty();
        }

        boolean hasProgress() {
            return progress >= 0;
        }

        boolean isFoodDelivery() {
            return "foodDelivery".equalsIgnoreCase(scene)
                    || "food_delivery".equalsIgnoreCase(business)
                    || "takeout".equalsIgnoreCase(business);
        }

        boolean isCarHailing() {
            return "carHailing".equalsIgnoreCase(scene)
                    || "taxi".equalsIgnoreCase(business)
                    || "ride_hailing".equalsIgnoreCase(business);
        }

        boolean isVerificationCode() {
            return "verifyCode".equalsIgnoreCase(scene)
                    || "verificationCode".equalsIgnoreCase(business)
                    || "verify_code".equalsIgnoreCase(business);
        }
    }

    /**
     * 尝试从 {@link StatusBarNotification} 解析 HyperOS 焦点通知。
     * 若不是焦点通知或解析失败则返回 {@code null}。
     */
    static FocusData parse(StatusBarNotification sbn, Context ctx) {
        if (sbn == null || sbn.getNotification() == null) {
            return null;
        }
        return parse(sbn.getNotification(), ctx, sbn.getPackageName(), sbn);
    }

    static FocusData parse(Notification notification, Context ctx,
                           String packageName, StatusBarNotification sbn) {
        if (notification == null) {
            return null;
        }
        final Bundle extras = notification.extras;
        if (extras == null) {
            return null;
        }
        final String rawJson = firstNonEmpty(
                extras.getString(KEY_FOCUS_PARAM),
                extras.getString(KEY_FOCUS_PARAM_CUSTOM));
        return parsePayload(rawJson, packageName, notification, sbn, ctx);
    }

    /** 同一解析入口也能处理只有 miui.focus.param 的快照。 */
    static FocusData parsePayload(String rawJson, String packageName, Notification notification,
                                  StatusBarNotification sbn, Context ctx) {
        final Bundle extras = notification == null ? null : notification.extras;
        final String tickerExtra = extras == null ? null : extras.getString(KEY_FOCUS_TICKER);
        final Bundle pics = extras == null ? null : extras.getBundle(KEY_FOCUS_PICS);
        final boolean hasFocusRv = extras != null && hasAnyFocusRv(extras);
        if (rawJson.isEmpty() && (tickerExtra == null || tickerExtra.trim().isEmpty()) && !hasFocusRv) {
            return null;
        }

        try {
            final FocusData data = new FocusData();
            if (tickerExtra != null && !tickerExtra.trim().isEmpty()) {
                data.islandText = tickerExtra.trim();
            }

            String progressPicKey = "";
            String mainPicKey = "";
            if (!rawJson.isEmpty()) {
                final JSONObject root = new JSONObject(rawJson);

                // 优先解析 param_v2（HyperOS 1/2/3 主流协议），再回退 root 顶层（v1 协议）
                final JSONObject v2 = root.optJSONObject("param_v2");
                final JSONObject src = v2 != null ? v2 : root;
                data.scene = firstNonEmpty(root.optString("scene"), src.optString("scene"));
                data.business = firstNonEmpty(src.optString("business"), root.optString("business"));
                if (root.optBoolean("cancel") || src.optBoolean("cancel")) {
                    data.cancelled = true;
                    return data;
                }

                // 1) baseInfo / chatInfo / animTextInfo / coverInfo
                final JSONObject baseInfo = src.optJSONObject("baseInfo");
                if (baseInfo != null) {
                    data.title = firstNonEmpty(data.title, baseInfo.optString("title"));
                    data.subTitle = firstNonEmpty(data.subTitle, baseInfo.optString("subTitle"));
                    data.content = firstNonEmpty(data.content, baseInfo.optString("content"));
                    data.subContent = firstNonEmpty(data.subContent, baseInfo.optString("subContent"));
                }
                final JSONObject chatInfo = src.optJSONObject("chatInfo");
                if (chatInfo != null) {
                    data.title = firstNonEmpty(data.title, chatInfo.optString("title"));
                    data.content = firstNonEmpty(data.content, chatInfo.optString("content"));
                }
                final JSONObject animTextInfo = src.optJSONObject("animTextInfo");
                if (animTextInfo != null) {
                    data.title = firstNonEmpty(data.title, animTextInfo.optString("title"));
                    data.content = firstNonEmpty(data.content, animTextInfo.optString("content"));
                }
                final JSONObject coverInfo = src.optJSONObject("coverInfo");
                if (coverInfo != null) {
                    data.title = firstNonEmpty(data.title, coverInfo.optString("title"));
                    data.content = firstNonEmpty(data.content, coverInfo.optString("content"));
                }
                final JSONObject iconTextInfo = src.optJSONObject("iconTextInfo");
                if (iconTextInfo != null) {
                    data.title = firstNonEmpty(data.title, iconTextInfo.optString("title"));
                    data.content = firstNonEmpty(data.content, iconTextInfo.optString("content"));
                    data.subContent = firstNonEmpty(data.subContent, iconTextInfo.optString("subContent"));
                }
                final JSONObject hintInfo = src.optJSONObject("hintInfo");
                if (hintInfo != null) {
                    data.subContent = firstNonEmpty(data.subContent,
                            joinNonEmpty(" ", hintInfo.optString("title"), hintInfo.optString("content")));
                }

                // 2) highlightInfo / highlightInfoV3（常见于导航主转向、车牌、取餐码、剩余时间）
                final JSONObject hl = src.optJSONObject("highlightInfo");
                if (hl != null) {
                    data.highlightTitle = firstNonEmpty(hl.optString("title"), hl.optString("highLightText"));
                    data.highlightContent = firstNonEmpty(hl.optString("content"), hl.optString("subContent"));
                }
                final JSONObject hl3 = src.optJSONObject("highlightInfoV3");
                if (hl3 != null) {
                    data.highlightTitle = firstNonEmpty(data.highlightTitle, hl3.optString("primaryText"));
                    data.highlightContent = firstNonEmpty(data.highlightContent, hl3.optString("secondaryText"));
                }

                // 3) 顶层 v1 兜底字段
                data.title = firstNonEmpty(data.title, src.optString("title"), root.optString("title"));
                data.content = firstNonEmpty(data.content, src.optString("content"), root.optString("content"));
                data.subContent = firstNonEmpty(data.subContent, src.optString("subTitle"), root.optString("subTitle"));
                data.desc1 = firstNonEmpty(data.desc1, src.optString("desc1"), root.optString("desc1"));

                if (data.title.isEmpty() && !data.highlightTitle.isEmpty()) {
                    data.title = data.highlightTitle;
                }
                if (data.content.isEmpty() && !data.highlightContent.isEmpty()) {
                    data.content = data.highlightContent;
                }

                // 4) progressInfo / multiProgressInfo（真实进度百分比 + 滑块图标 + 主题色）
                final JSONObject multiProg = src.optJSONObject("multiProgressInfo");
                if (multiProg != null) {
                    if (multiProg.has("progress")) {
                        data.progress = clampPercent(multiProg.optInt("progress", -1));
                    }
                    data.progressPoints = multiProg.optInt("points", 0);
                    data.progressColor = parseColorSafe(multiProg.optString("color"));
                    progressPicKey = firstNonEmpty(multiProg.optString("picForward"),
                            multiProg.optString("picMiddle"));
                }
                final JSONObject prog = src.optJSONObject("progressInfo");
                if (prog != null) {
                    if (data.progress < 0 && prog.has("progress")) {
                        data.progress = clampPercent(prog.optInt("progress", -1));
                    }
                    if (data.progressColor == 0) {
                        data.progressColor = parseColorSafe(firstNonEmpty(
                                prog.optString("colorProgress"), prog.optString("colorProgressEnd")));
                    }
                    if (progressPicKey.isEmpty()) {
                        progressPicKey = firstNonEmpty(prog.optString("picForward"),
                                pickForwardPicFromBundle(pics),
                                prog.optString("picEnd"));
                    }
                }
                if (data.progress < 0 && src.has("progress")) {
                    data.progress = clampPercent(src.optInt("progress", -1));
                }
                if (data.progress < 0 && root.has("progress")) {
                    data.progress = clampPercent(root.optInt("progress", -1));
                }

                // 5) param_island（HyperOS 2/3 超级岛）与 ticker / aodTitle
                String islandPicKey = "";
                JSONObject island = src.optJSONObject("param_island");
                if (island == null && v2 != null) {
                    island = root.optJSONObject("param_island");
                }
                if (island != null) {
                    data.islandTimeoutSec = island.optInt("islandTimeout", 0);
                    if (data.progressColor == 0) {
                        data.progressColor = parseColorSafe(island.optString("highlightColor"));
                    }
                    final JSONObject big = island.optJSONObject("bigIslandArea");
                    if (big != null) {
                        final JSONObject right = big.optJSONObject("imageTextInfoRight");
                        final JSONObject left = big.optJSONObject("imageTextInfoLeft");
                        final JSONObject digit = big.optJSONObject("fixedWidthDigitInfo");
                        final JSONObject sameDigit = big.optJSONObject("sameWidthDigitInfo");
                        final JSONObject directText = big.optJSONObject("textInfo");
                        if (right != null) {
                            final JSONObject ti = right.optJSONObject("textInfo");
                            if (ti != null) {
                                final String rt = joinNonEmpty("", ti.optString("title"), ti.optString("content"));
                                data.islandRightText = firstNonEmpty(data.islandRightText, rt);
                                data.islandText = firstNonEmpty(data.islandText,
                                        ti.optString("title"), ti.optString("content"));
                            }
                        }
                        if (directText != null) {
                            final String dt = joinNonEmpty("", directText.optString("title"),
                                    directText.optString("content"));
                            data.islandRightText = firstNonEmpty(data.islandRightText, dt);
                            if (data.islandText.isEmpty()) {
                                data.islandText = firstNonEmpty(directText.optString("title"),
                                        directText.optString("content"));
                            }
                        }
                        if (digit != null) {
                            final String fd = joinNonEmpty("", digit.optString("digit"), digit.optString("content"));
                            data.islandRightText = firstNonEmpty(data.islandRightText, fd);
                            if (data.islandText.isEmpty()) {
                                data.islandText = firstNonEmpty(fd, digit.optString("digit"), digit.optString("content"));
                            }
                        }
                        if (sameDigit != null) {
                            final String sd = joinNonEmpty("", sameDigit.optString("digit"), sameDigit.optString("content"));
                            data.islandRightText = firstNonEmpty(data.islandRightText, sd);
                            if (data.islandText.isEmpty()) {
                                data.islandText = firstNonEmpty(sd, sameDigit.optString("digit"), sameDigit.optString("content"));
                            }
                        }
                        if (left != null) {
                            final JSONObject ti = left.optJSONObject("textInfo");
                            if (ti != null) {
                                data.islandLeftText = firstNonEmpty(data.islandLeftText,
                                        ti.optString("title"), ti.optString("content"));
                                if (data.islandText.isEmpty()) {
                                    data.islandText = firstNonEmpty(ti.optString("title"), ti.optString("content"));
                                }
                            }
                            final JSONObject pi = left.optJSONObject("picInfo");
                            if (pi != null) {
                                islandPicKey = firstNonEmpty(pi.optString("pic"),
                                        pi.optString("picDark"), pi.optString("picLight"));
                            }
                        }
                    }
                    if (islandPicKey.isEmpty()) {
                        final JSONObject small = island.optJSONObject("smallIslandArea");
                        if (small != null) {
                            final JSONObject spi = small.optJSONObject("picInfo");
                            if (spi != null) {
                                islandPicKey = firstNonEmpty(spi.optString("pic"),
                                        spi.optString("picDark"), spi.optString("picLight"));
                            }
                            if (islandPicKey.isEmpty()) {
                                final JSONObject cpi = small.optJSONObject("combinePicInfo");
                                final JSONObject inner = cpi != null ? cpi.optJSONObject("picInfo") : null;
                                if (inner != null) {
                                    islandPicKey = firstNonEmpty(inner.optString("pic"),
                                            inner.optString("picDark"));
                                }
                            }
                            if (islandPicKey.isEmpty()) {
                                islandPicKey = firstNonEmpty(small.optString("pic"),
                                        small.optString("picDark"), small.optString("picLight"));
                            }
                        }
                    }
                }
                if (data.islandRightText.isEmpty()) {
                    data.islandRightText = firstNonEmpty(src.optString("aodTitle"), root.optString("aodTitle"));
                }
                data.islandPicKey = islandPicKey;
                if (data.islandText.isEmpty()) {
                    data.islandText = firstNonEmpty(
                            src.optString("aodTitle"), root.optString("aodTitle"),
                            src.optString("ticker"), root.optString("ticker"));
                }

                // 清理淘宝闪购/饿了么等在 baseInfo.title 里带入的 <font color='...'> 富文本标签
                data.title = stripHtml(data.title);
                data.subTitle = stripHtml(data.subTitle);
                data.content = stripHtml(data.content);
                data.subContent = stripHtml(data.subContent);
                data.desc1 = stripHtml(data.desc1);
                data.highlightTitle = stripHtml(data.highlightTitle);
                data.highlightContent = stripHtml(data.highlightContent);
                data.islandText = stripHtml(data.islandText);
                data.islandLeftText = stripHtml(data.islandLeftText);
                data.islandRightText = stripHtml(data.islandRightText);

                // 6) 主图标 key：导航类应用及短信验证码优先取手机超级岛左侧图标（islandPicKey），
                //    其次再取 picInfo / highlightInfo.picFunction / tickerPic。
                final boolean isMapPkg = "com.baidu.BaiduMap".equals(packageName)
                        || "com.autonavi.minimap".equals(packageName);
                if ((isMapPkg || data.isVerificationCode()) && !islandPicKey.isEmpty()) {
                    mainPicKey = islandPicKey;
                }
                if (mainPicKey.isEmpty()) {
                    final JSONObject picInfo = src.optJSONObject("picInfo");
                    if (picInfo != null) {
                        mainPicKey = firstNonEmpty(picInfo.optString("pic"),
                                picInfo.optString("picDark"), picInfo.optString("picLight"));
                    }
                }
                if (mainPicKey.isEmpty() && hl != null) {
                    mainPicKey = firstNonEmpty(hl.optString("picFunction"));
                }
                if (mainPicKey.isEmpty() && chatInfo != null) {
                    mainPicKey = firstNonEmpty(chatInfo.optString("picProfile"));
                }
                if (mainPicKey.isEmpty() && coverInfo != null) {
                    mainPicKey = firstNonEmpty(coverInfo.optString("picCover"));
                }
                if (mainPicKey.isEmpty() && iconTextInfo != null) {
                    final JSONObject animIconInfo = iconTextInfo.optJSONObject("animIconInfo");
                    if (animIconInfo != null) {
                        mainPicKey = firstNonEmpty(animIconInfo.optString("src"));
                    }
                }
                if (mainPicKey.isEmpty()) {
                    mainPicKey = firstNonEmpty(islandPicKey, src.optString("tickerPic"),
                            src.optString("pic"), root.optString("pic"));
                }
                // 淘宝外卖将店名放在 baseInfo.subContent，整段 JSON 中的链接、标识符
                // 不能拿来匹配通用快递缩写。保留完整 subContent 给展开详情。
                if (TaobaoSeedlingData.PACKAGE_NAME.equals(packageName) && data.isFoodDelivery()) {
                    String explicit = firstNonEmpty(shopName(baseInfo), shopName(src), shopName(root));
                    String shop = stripHtml(explicit);
                    if (shop.isEmpty() && baseInfo != null && baseInfo.optInt("type", 0) == 2) {
                        shop = TaobaoSeedlingData.shopFromSubContent(
                                stripHtml(baseInfo.optString("subContent")), data);
                    }
                    data.brandName = firstNonEmpty(PickupCardHelper.merchantFromState(shop),
                            PickupCardHelper.extractBrandNameFromPics(pics, data.islandPicKey, mainPicKey, ""));
                } else {
                    data.brandName = PickupCardHelper.extractBrandNameFromPics(
                            pics, data.islandPicKey, mainPicKey, rawJson);
                }
            } else if (pics != null) {
                data.brandName = PickupCardHelper.extractBrandNameFromPics(
                        pics, data.islandPicKey, mainPicKey, "");
            }
            if (data.islandPicKey.isEmpty() && pics != null) {
                for (String sceneKey : new String[]{"queue", "locker", "drink", "food", "pickup_code", "calendar"}) {
                    if (pics.containsKey(sceneKey)) {
                        data.islandPicKey = sceneKey;
                        break;
                    }
                }
            }
            if (data.isVerificationCode() && extras != null) {
                final String vc = firstNonEmpty(
                        extras.getString("verify_code"),
                        extras.getString("vc_copy_text"));
                if (!vc.isEmpty()) {
                    data.highlightTitle = firstNonEmpty(data.highlightTitle, vc);
                }
                if (data.content.isEmpty()) {
                    data.content = firstNonEmpty(
                            data.desc1,
                            AmapFluidBridge.clean(extras.getCharSequence(Notification.EXTRA_TITLE)));
                }
            }

            // 7) 标准 Notification.EXTRA_PROGRESS 兜底
            if (data.progress < 0 && extras != null && extras.containsKey(Notification.EXTRA_PROGRESS)
                    && extras.containsKey(Notification.EXTRA_PROGRESS_MAX)) {
                final int max = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
                final int cur = extras.getInt(Notification.EXTRA_PROGRESS, -1);
                if (max > 0 && cur >= 0) {
                    data.progress = clampPercent((int) Math.round(cur * 100.0 / max));
                }
            }

            // 8) miui.focus.pics 提取图标（优先 ticker_pic/ado_pic，跳过关闭勾 mark_v2）
            if (pics != null) {
                if (mainPicKey.isEmpty()) {
                    if (pics.containsKey(KEY_FOCUS_PIC_TICKER)) {
                        mainPicKey = KEY_FOCUS_PIC_TICKER;
                    } else if (pics.containsKey("miui.focus.pic_ado_pic")) {
                        mainPicKey = "miui.focus.pic_ado_pic";
                    }
                }
                data.mainIconPng = extractPicPng(pics, mainPicKey, ctx, packageName);
                if (data.isVerificationCode()) {
                    dev.ohealth.bridge.Xp.log(TAG, "[FOCUS] verifyCode icon key=" + mainPicKey
                            + " bytes=" + (data.mainIconPng == null ? 0 : data.mainIconPng.length));
                } else if (data.mainIconPng == null) {
                    data.mainIconPng = findFallbackFocusPic(pics, progressPicKey, ctx, packageName);
                }
                data.progressIconPng = extractPicPng(pics, progressPicKey, ctx, packageName);
            }

            // 8b) 从超级岛 RemoteViews 提取大尺寸商品实拍图（原始分辨率 PNG，供 D19 WebP 分片）
            if (!data.isFoodDelivery() && notification != null) {
                data.productRawPng = PickupCardHelper.extractIslandProductRawPng(extras, notification, ctx);
            }

            // 9) 只要存在自定义焦点 RemoteViews（miui.focus.rv / rv.island.expand / rvBar），
            //    就必须展开提取全部可见 TextView / ProgressBar / ImageView：
            //    12306、百度地图等在 miui.focus.param 里往往只放了 "购票成功通知" 等占位标题，
            //    真正的车次/站点/时间/座位/检票口全在 miui.focus.rv 里。
            if (hasFocusRv && sbn != null) {
                FluidNotificationContent.enrichFromFocusRemoteViews(sbn, data, ctx);
            }
            boolean flashText = TaobaoSeedlingData.PACKAGE_NAME.equals(packageName)
                    && data.isFoodDelivery() && (!data.islandLeftText.isEmpty()
                    || !data.islandRightText.isEmpty() || !data.islandText.isEmpty()
                    || !data.subTitle.isEmpty() || !data.subContent.isEmpty() || !data.desc1.isEmpty());
            boolean islandText = !data.islandLeftText.isEmpty()
                    || !data.islandRightText.isEmpty() || !data.islandText.isEmpty();
            return (data.hasText() || flashText || islandText || data.hasProgress()
                    || data.mainIconPng != null) ? data : null;
        } catch (Throwable t) {
            Log.w(TAG, "[FOCUS] parse failed for " + packageName + ": " + t.getClass().getSimpleName());
            return null;
        }
    }

    static boolean hasAnyFocusRv(Bundle extras) {
        for (String key : FOCUS_RV_KEYS) {
            if (extras.getParcelable(key) != null) {
                return true;
            }
        }
        return false;
    }

    private static byte[] extractPicPng(Bundle pics, String key, Context ctx, String srcPkg) {
        if (pics == null || key == null || key.isEmpty()) {
            return null;
        }
        try {
            final Object obj = pics.get(key);
            if (obj == null) {
                return null;
            }
            if (obj instanceof Bitmap) {
                final Bitmap bmp = (Bitmap) obj;
                if (bmp.isRecycled()) {
                    return null;
                }
                return FluidNotificationContent.bitmapToPng(bmp);
            }
            if (obj instanceof Icon && ctx != null) {
                final Icon icon = (Icon) obj;
                String resPkg = srcPkg;
                int resId = 0;
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    try {
                        if (icon.getType() == Icon.TYPE_RESOURCE) {
                            resId = icon.getResId();
                            final String iconPkg = icon.getResPackage();
                            if (iconPkg != null && !iconPkg.isEmpty()) {
                                resPkg = iconPkg;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                byte[] fallbackPng = null;
                if (resPkg != null && !resPkg.isEmpty() && !resPkg.equals(ctx.getPackageName())) {
                    try {
                        final Context pkgCtx = ctx.createPackageContext(
                                resPkg, Context.CONTEXT_IGNORE_SECURITY);
                        final Drawable d = icon.loadDrawable(pkgCtx);
                        final byte[] candidate = renderDrawableToPng(d, true);
                        if (candidate != null) {
                            return candidate;
                        }
                        if (fallbackPng == null) {
                            fallbackPng = renderDrawableToPng(d, false);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    final Drawable d = icon.loadDrawable(ctx);
                    final byte[] candidate = renderDrawableToPng(d, true);
                    if (candidate != null) {
                        return candidate;
                    }
                    if (fallbackPng == null) {
                        fallbackPng = renderDrawableToPng(d, false);
                    }
                } catch (Throwable ignored) {
                }
                if (resId != 0 && resPkg != null && !resPkg.isEmpty()) {
                    try {
                        final Drawable d = ctx.getPackageManager()
                                .getResourcesForApplication(resPkg).getDrawable(resId, null);
                        final byte[] candidate = renderDrawableToPng(d, true);
                        if (candidate != null) {
                            return candidate;
                        }
                        if (fallbackPng == null) {
                            fallbackPng = renderDrawableToPng(d, false);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return fallbackPng;
            }
            return null;
        } catch (Throwable t) {
            Log.d(TAG, "[FOCUS] pic extract failed key=" + key + ": " + t.getClass().getSimpleName());
            return null;
        }
    }

    private static byte[] renderDrawableToPng(Drawable d) {
        return renderDrawableToPng(d, true);
    }

    private static byte[] renderDrawableToPng(Drawable d, boolean requireVisible) {
        if (d == null) {
            return null;
        }
        final boolean isBitmap = d instanceof BitmapDrawable;
        final Bitmap bmp = drawableToBitmap(d);
        if (bmp == null || bmp.isRecycled()) {
            return null;
        }
        try {
            if (requireVisible && !isBitmapVisible(bmp)) {
                return null;
            }
            return FluidNotificationContent.bitmapToPng(bmp);
        } finally {
            if (!isBitmap && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    private static boolean isBitmapVisible(Bitmap bmp) {
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        if (w <= 0 || h <= 0) {
            return false;
        }
        try {
            for (int iy = 0; iy < 5; iy++) {
                final int y = Math.min(h - 1, (h * (iy * 2 + 1)) / 10);
                for (int ix = 0; ix < 5; ix++) {
                    final int x = Math.min(w - 1, (w * (ix * 2 + 1)) / 10);
                    if (((bmp.getPixel(x, y) >>> 24) & 0xFF) > 8) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 当 JSON 里未直接给出有效 key 时，扫描 miui.focus.pics 优先找转向/导航/岛图标。 */
    private static byte[] findFallbackFocusPic(Bundle pics, String skipKey,
                                               Context ctx, String srcPkg) {
        String bestKey = null;
        for (String k : pics.keySet()) {
            if (k == null || k.equals(skipKey)) {
                continue;
            }
            final String low = k.toLowerCase();
            if (low.contains("bg") || low.contains("app_icon") || low.contains("logo") || low.contains("mark")
                    || low.contains("copy") || low.contains("satellite") || low.contains("action")
                    || low.contains("close") || low.contains("dismiss")) {
                continue;
            }
            if (low.contains("turn") || low.contains("arrow") || low.contains("nav")
                    || low.contains("guide") || low.contains("island") || low.contains("ticker")) {
                final byte[] png = extractPicPng(pics, k, ctx, srcPkg);
                if (png != null) {
                    return png;
                }
            }
            if (bestKey == null) {
                bestKey = k;
            }
        }
        return bestKey != null ? extractPicPng(pics, bestKey, ctx, srcPkg) : null;
    }

    private static Bitmap drawableToBitmap(Drawable d) {
        if (d instanceof BitmapDrawable) {
            return ((BitmapDrawable) d).getBitmap();
        }
        final int target = 96;
        final int iw = d.getIntrinsicWidth();
        final int ih = d.getIntrinsicHeight();
        final int w;
        final int h;
        if (iw <= 0 || ih <= 0) {
            w = target;
            h = target;
        } else {
            final int maxSide = Math.max(iw, ih);
            if (maxSide < target) {
                w = Math.max(1, Math.round((float) iw * target / maxSide));
                h = Math.max(1, Math.round((float) ih * target / maxSide));
            } else {
                w = iw;
                h = ih;
            }
        }
        final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        final Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, w, h);
        d.draw(c);
        return bmp;
    }

    private static int clampPercent(int p) {
        if (p < 0) {
            return -1;
        }
        return Math.min(100, p);
    }

    private static int parseColorSafe(String s) {
        if (s == null) {
            return 0;
        }
        String t = s.trim();
        if (t.isEmpty()) {
            return 0;
        }
        try {
            if (t.charAt(0) == '#') {
                if (t.length() == 7) {
                    return 0xFF000000 | (int) Long.parseLong(t.substring(1), 16);
                }
                if (t.length() == 9) {
                    return (int) Long.parseLong(t.substring(1), 16);
                }
            }
            return Color.parseColor(t);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String shopName(JSONObject object) {
        if (object == null) return "";
        return firstNonEmpty(object.optString("shopName"), object.optString("storeName"),
                object.optString("merchantName"), object.optString("brandName"));
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String pickForwardPicFromBundle(Bundle pics) {
        if (pics == null || pics.isEmpty()) {
            return "";
        }
        final String[] candidates = {
                "miui.focus.pic_forward_wait",
                "miui.focus.pic_forward",
                "miui.focus.pic_forward_box"
        };
        for (String key : candidates) {
            if (pics.containsKey(key) && pics.get(key) != null) {
                return key;
            }
        }
        return "";
    }

    /** 剥离淘宝闪购/饿了么等在 title 中嵌入的 {@code <font color='...'>...</font>} HTML 标签。 */
    private static String stripHtml(String s) {
        if (s == null || s.isEmpty() || s.indexOf('<') < 0) {
            return s == null ? "" : s.trim();
        }
        return s.replaceAll("<[^>]+>", "")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .trim();
    }

    private static String joinNonEmpty(String sep, String a, String b) {
        final String sa = a == null ? "" : a.trim();
        final String sb = b == null ? "" : b.trim();
        if (sa.isEmpty()) {
            return sb;
        }
        if (sb.isEmpty() || sb.equals(sa)) {
            return sa;
        }
        return sa + sep + sb;
    }
}
