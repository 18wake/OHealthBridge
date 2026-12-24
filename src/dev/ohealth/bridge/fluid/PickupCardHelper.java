/* Adapted from WatchBridge (酷安@无心者眠) for OHealthBridge. */
package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.RemoteViews;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 取餐码 / 取单码 / 取件码三态流体云辅助工具（集成自 WatchBridge，致谢：酷安@无心者眠）。
 *
 * <p>核心能力：
 * <ol>
 *   <li>从超级岛 {@code miui.focus.rv*} 提取大尺寸商品实拍图并编码为 &ge; 20KB WebP（{@code D19} 分片通道）；</li>
 *   <li>对 PNG / WebP 做人眼不可见的中心像素微扰（{@code pngWithNonce} / {@code webpWithNonce}），
 *       绕过 OPPO 健康 {@code ConverterWorker} 的同图 MD5 去重；</li>
 *   <li>从 {@code miui.focus.pics} / 文案中提取真实品牌名与品牌强调色，并在同一张卡片内缓存，
 *       避免小爱记忆摘要帧（"实时活动"）覆盖品牌图、商品图与商户名。</li>
 * </ol>
 */
final class PickupCardHelper {

    private static final String TAG = "OHealthBridge.Fluid";
    private static final int MIN_SPLIT_WEBP_BYTES = 20000;

    static String md5Hex(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return Integer.toHexString(java.util.Arrays.hashCode(data));
        }
    }

    private static final String[] PICKUP_LABELS = {
            "取餐码", "取单码", "取件码", "提货码", "自提码",
            "取货码", "取票码", "凭证码", "核销码", "取餐", "取件"
    };

    private static final String[] STATE_PREFIXES = {
            "等待商家接单", "商家已接单", "骑手已取餐", "已出餐",
            "制作中", "已接单", "可自提", "已送达", "请取餐",
            "取餐码", "取单码", "取件码"
    };

    private static final String[][] PIC_KEY_BRANDS = {
            // 快递/物流（长 key 在前，避免 jd 抢先命中 jtexpress）
            {"jtexpress", "极兔速递"}, {"jt", "极兔速递"},
            {"zto", "中通快递"}, {"sfexpress", "顺丰速运"}, {"sf", "顺丰速运"},
            {"yto", "圆通速递"}, {"sto", "申通快递"}, {"yunda", "韵达快递"},
            {"yd", "韵达快递"}, {"jdlogistics", "京东快递"}, {"jd", "京东快递"},
            {"ems", "EMS"}, {"post", "中国邮政"}, {"deppon", "德邦快递"},
            {"cainiao", "菜鸟驿站"}, {"best", "百世快递"}, {"ttk", "天天快递"},
            {"sure", "速尔快递"}, {"uc", "优速快递"}, {"zhaijisong", "宅急送"},
            {"youzhengguoji", "邮政"},
            // 茶饮/咖啡/快餐
            {"mixue", "蜜雪冰城"}, {"chagee", "霸王茶姬"}, {"heytea", "喜茶"},
            {"nayuki", "奈雪的茶"}, {"chabaidao", "茶百道"}, {"guming", "古茗"},
            {"shuyi", "书亦烧仙草"}, {"coco", "CoCo都可"}, {"yidiandian", "一点点"},
            {"starbucks", "星巴克"}, {"mcdonalds", "麦当劳"}, {"luckin", "瑞幸咖啡"},
            {"cotti", "库迪咖啡"}, {"kfc", "肯德基"}
    };

    private static final Pattern CODE_AFTER_LABEL_RE = Pattern.compile(
            "(?:取餐码|取单码|取件码|提货码|自提码|取货码|取票码|凭证码|核销码|凭码)"
                    + "[：:\\s#为是]*([A-Za-z0-9-]{2,12})(?![A-Za-z0-9_-]|[:：][0-9])");

    private static final Pattern CODE_TOKEN_RE = Pattern.compile(
            "(?<![A-Za-z0-9_-])([A-Za-z0-9-]{3,8})(?![A-Za-z0-9_-]|[:：][0-9])");

    private static final AtomicInteger sPngNonce = new AtomicInteger(0);
    private static final AtomicInteger sWebpNonce = new AtomicInteger(0);

    /** 仅由对应的通知卡片持有，撤卡或换码时一并丢弃。 */
    static final class Assets {
        final String code;
        String merchant = "";
        int color;
        byte[] logo;
        byte[] product;

        Assets(String code, Assets previous) {
            this.code = code;
            if (!code.isEmpty() && previous != null && code.equals(previous.code)) {
                merchant = previous.merchant;
                color = previous.color;
                logo = previous.logo;
                product = previous.product;
            }
        }
    }

    private PickupCardHelper() {
    }

    static int nextPngNonce() {
        return (sPngNonce.incrementAndGet() % 65534) + 1;
    }

    static int nextWebpNonce() {
        return (sWebpNonce.incrementAndGet() % 4094) + 1;
    }

    static String extractPickupLabel(String... texts) {
        if (texts == null) {
            return null;
        }
        for (String text : texts) {
            if (text == null || text.isEmpty()) {
                continue;
            }
            for (String label : PICKUP_LABELS) {
                if (text.contains(label)) {
                    return label;
                }
            }
        }
        return null;
    }

    static boolean looksLikeCode(String s) {
        if (s == null) {
            return false;
        }
        final String t = s.trim();
        if (t.length() < 2 || t.length() > 12) {
            return false;
        }
        return t.matches("[A-Za-z0-9]+(?:-[A-Za-z0-9]+){0,3}") && t.matches(".*[0-9].*");
    }

    static String labeledCode(String text) {
        if (text == null) return "";
        Matcher matcher = CODE_AFTER_LABEL_RE.matcher(text);
        while (matcher.find()) {
            if (looksLikeCode(matcher.group(1))) return matcher.group(1);
        }
        return "";
    }

    static String findCodeInText(String text) {
        if (text == null || text.isEmpty()) return "";
        String labeled = labeledCode(text);
        if (!labeled.isEmpty()) return labeled;
        final Matcher tokenM = CODE_TOKEN_RE.matcher(text);
        while (tokenM.find()) {
            final String token = tokenM.group(1);
            if (!looksLikeCode(token)) {
                continue;
            }
            if (token.matches("20\\d{2}") || token.matches("\\d{1,2}")) {
                continue;
            }
            return token;
        }
        return "";
    }

    static String extractBrandNameFromPics(Bundle pics, String rawJson) {
        final StringBuilder keys = new StringBuilder();
        if (pics != null) {
            for (String k : pics.keySet()) {
                if (k != null) {
                    keys.append(k).append(' ');
                }
            }
        }
        if (rawJson != null && !rawJson.isEmpty()) {
            keys.append(rawJson);
        }
        final String hay = keys.toString().toLowerCase(Locale.US);
        if (hay.trim().isEmpty()) {
            return "";
        }
        for (String[] entry : PIC_KEY_BRANDS) {
            if (hay.contains(entry[0])) {
                return entry[1];
            }
        }
        return "";
    }

    /**
     * 从正文或副标题中提取干净的商户短名（去掉前置符号、状态前缀及括号内分店名）。
     */
    static String merchantFromState(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "";
        }
        String s = raw.trim();
        while (s.startsWith("·") || s.startsWith("•") || s.startsWith("・")) {
            s = s.substring(1).trim();
        }
        for (String prefix : STATE_PREFIXES) {
            if (s.startsWith(prefix)) {
                s = s.substring(prefix.length()).trim();
                break;
            }
        }
        while (s.startsWith("·") || s.startsWith("•") || s.startsWith("・")) {
            s = s.substring(1).trim();
        }
        final int dot = s.lastIndexOf(" · ");
        if (dot > 0 && dot < s.length() - 3) {
            s = s.substring(dot + 3).trim();
        }
        final int lp = s.indexOf('(');
        final int lf = s.indexOf('（');
        final int cut = (lp < 0) ? lf : (lf < 0 ? lp : Math.min(lp, lf));
        if (cut > 0) {
            s = s.substring(0, cut).trim();
        }
        if ("实时活动".equals(s)) {
            return "";
        }
        return s;
    }

    /** 按品牌名返回取餐码强调色；返回 0 表示沿用默认白色或超级岛下发色。 */
    static int brandAccentColor(String merchant, String context) {
        final String s = ((merchant == null ? "" : merchant) + " "
                + (context == null ? "" : context)).toLowerCase(Locale.US);
        if (s.contains("库迪") || s.contains("cotti") || s.contains("costa") || s.contains("冰美式")) {
            return 0xFFC41E47;
        }
        if (s.contains("瑞幸") || s.contains("luckin")) {
            return 0xFF1F4FD8;
        }
        if (s.contains("蜜雪") || s.contains("mixue")) {
            return 0xFFD81E2C;
        }
        if (s.contains("霸王茶姬") || s.contains("chagee")) {
            return 0xFFD32F2F;
        }
        if (s.contains("星巴克") || s.contains("starbucks")) {
            return 0xFF00704A;
        }
        return 0;
    }

    /**
     * 从 HyperOS 超级岛 RemoteViews 提取最大尺寸商品图片并导出原始分辨率 PNG（供 D19 WebP 分片使用）。
     */
    static byte[] extractIslandProductRawPng(Bundle extras, Notification n) {
        return extractIslandProductRawPng(extras, n, null);
    }

    static byte[] extractIslandProductRawPng(Bundle extras, Notification n, Context ctx) {
        final String[] rvKeys = {
                "miui.focus.rv.island.expand",
                "miui.focus.rv",
                "miui.focus.rvNight",
                "miui.focus.rv.tiny"
        };
        final List<RemoteViews> rvs = new ArrayList<>();
        if (extras != null) {
            for (String key : rvKeys) {
                final Object v = extras.getParcelable(key);
                if (v instanceof RemoteViews) {
                    rvs.add((RemoteViews) v);
                }
            }
        }
        if (n != null && n.bigContentView != null) {
            rvs.add(n.bigContentView);
        }
        if (rvs.isEmpty()) {
            return null;
        }
        try {
            Bitmap best = null;
            boolean bestPreferred = false;
            long bestArea = 0L;
            for (RemoteViews rv : rvs) {
                final Context pkgCtx = resolveRvContext(ctx, rv);
                final List<Bitmap> cachedBitmaps = extractRvBitmapCache(rv);
                final Object actions = readFieldHierarchy(rv, "mActions");
                if (actions instanceof List) {
                    for (Object action : (List<?>) actions) {
                        if (action == null) {
                            continue;
                        }
                        final String idName = resolveActionIdName(action, pkgCtx);
                        if (isIgnoredProductViewId(idName)) {
                            continue;
                        }
                        final boolean preferred = isPreferredProductViewId(idName);
                        final Bitmap bmp = extractActionBitmap(action, pkgCtx, ctx, cachedBitmaps);
                        if (bmp == null || bmp.isRecycled()) {
                            continue;
                        }
                        final int w = bmp.getWidth();
                        final int h = bmp.getHeight();
                        final int minSide = Math.min(w, h);
                        final float ratio = (float) Math.max(w, h) / Math.max(1, minSide);
                        final long area = (long) w * h;
                        if (minSide < 64) {
                            continue;
                        }
                        if (!preferred && (ratio >= 2.2f || isSolidColorBitmap(bmp))) {
                            continue;
                        }
                        if (best == null
                                || (preferred && !bestPreferred)
                                || (preferred == bestPreferred && area > bestArea)) {
                            best = bmp;
                            bestPreferred = preferred;
                            bestArea = area;
                        }
                    }
                }
                if (best == null && cachedBitmaps != null) {
                    for (Bitmap bmp : cachedBitmaps) {
                        if (bmp == null || bmp.isRecycled()) {
                            continue;
                        }
                        final int w = bmp.getWidth();
                        final int h = bmp.getHeight();
                        final int minSide = Math.min(w, h);
                        final float ratio = (float) Math.max(w, h) / Math.max(1, minSide);
                        final long area = (long) w * h;
                        if (minSide >= 64 && ratio < 2.2f && !isSolidColorBitmap(bmp) && area > bestArea) {
                            best = bmp;
                            bestArea = area;
                        }
                    }
                }
            }
            if (best == null) {
                return null;
            }
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            best.compress(Bitmap.CompressFormat.PNG, 100, out);
            return out.toByteArray();
        } catch (Throwable t) {
            Log.d(TAG, "[PICKUP] extractIslandProductRawPng failed: " + t.getClass().getSimpleName());
            return null;
        }
    }

    static boolean isIgnoredProductViewId(String idName) {
        if (idName == null || idName.isEmpty()) {
            return false;
        }
        final String low = idName.toLowerCase(Locale.US);
        return low.contains("action_bg") || low.contains("btn") || low.contains("button")
                || low.contains("divider") || low.contains("mask");
    }

    static boolean isPreferredProductViewId(String idName) {
        if (idName == null || idName.isEmpty()) {
            return false;
        }
        final String low = idName.toLowerCase(Locale.US);
        return low.contains("focus_icon") || low.contains("product")
                || low.contains("cover") || low.contains("thumb");
    }

    static boolean isSolidColorBitmap(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) {
            return true;
        }
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        if (w <= 0 || h <= 0) {
            return true;
        }
        try {
            final int[] xs = {w / 4, w / 2, (w * 3) / 4};
            final int[] ys = {h / 4, h / 2, (h * 3) / 4};
            int firstOpaque = 0;
            boolean hasOpaque = false;
            for (int y : ys) {
                for (int x : xs) {
                    final int px = bmp.getPixel(x, y);
                    final int alpha = (px >>> 24) & 0xFF;
                    if (alpha < 16) {
                        continue;
                    }
                    if (!hasOpaque) {
                        firstOpaque = px;
                        hasOpaque = true;
                    } else if (colorDistance(firstOpaque, px) > 18) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int colorDistance(int c1, int c2) {
        final int dr = Math.abs(((c1 >>> 16) & 0xFF) - ((c2 >>> 16) & 0xFF));
        final int dg = Math.abs(((c1 >>> 8) & 0xFF) - ((c2 >>> 8) & 0xFF));
        final int db = Math.abs((c1 & 0xFF) - (c2 & 0xFF));
        return dr + dg + db;
    }

    private static Context resolveRvContext(Context ctx, RemoteViews rv) {
        if (ctx == null || rv == null) {
            return ctx;
        }
        final String rvPkg = rv.getPackage();
        if (rvPkg != null && !rvPkg.isEmpty()) {
            try {
                return ctx.createPackageContext(rvPkg, Context.CONTEXT_IGNORE_SECURITY);
            } catch (Throwable ignored) {
            }
        }
        return ctx;
    }

    @SuppressWarnings("unchecked")
    private static List<Bitmap> extractRvBitmapCache(RemoteViews rv) {
        final Object cache = readFieldHierarchy(rv, "mBitmapCache");
        if (cache == null) {
            return null;
        }
        final Object bitmaps = readFieldHierarchy(cache, "mBitmaps");
        if (bitmaps instanceof List) {
            return (List<Bitmap>) bitmaps;
        }
        return null;
    }

    private static String resolveActionIdName(Object action, Context pkgCtx) {
        final Object idObj = readFieldHierarchy(action, "viewId");
        if (!(idObj instanceof Integer)) {
            return "";
        }
        final int id = (Integer) idObj;
        if (id == View.NO_ID || id == 0 || pkgCtx == null) {
            return "";
        }
        try {
            return pkgCtx.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Bitmap extractActionBitmap(Object action, Context pkgCtx, Context ctx,
                                              List<Bitmap> cachedBitmaps) {
        final Context loadCtx = pkgCtx != null ? pkgCtx : ctx;
        for (Class<?> c = action.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    final Object fv = f.get(action);
                    if (fv instanceof Bitmap) {
                        return (Bitmap) fv;
                    }
                    if (fv instanceof Icon && loadCtx != null) {
                        final Bitmap fromIcon = loadIconBitmap((Icon) fv, loadCtx, ctx);
                        if (fromIcon != null) {
                            return fromIcon;
                        }
                    }
                    final String fname = f.getName();
                    if (fv instanceof Integer && cachedBitmaps != null
                            && ("bitmapId".equals(fname) || "mBitmapId".equals(fname))) {
                        final int idx = (Integer) fv;
                        if (idx >= 0 && idx < cachedBitmaps.size()) {
                            final Bitmap cached = cachedBitmaps.get(idx);
                            if (cached != null) {
                                return cached;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Bitmap loadIconBitmap(Icon icon, Context pkgCtx, Context fallbackCtx) {
        Drawable d = null;
        try {
            d = icon.loadDrawable(pkgCtx);
        } catch (Throwable ignored) {
        }
        if (d == null && fallbackCtx != null && fallbackCtx != pkgCtx) {
            try {
                d = icon.loadDrawable(fallbackCtx);
            } catch (Throwable ignored) {
            }
        }
        if (d == null) {
            return null;
        }
        if (d instanceof BitmapDrawable) {
            return ((BitmapDrawable) d).getBitmap();
        }
        final int w = Math.max(1, d.getIntrinsicWidth());
        final int h = Math.max(1, d.getIntrinsicHeight());
        final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(bmp);
        d.setBounds(0, 0, w, h);
        d.draw(canvas);
        return bmp;
    }

    private static Object readFieldHierarchy(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                final Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * D19 卡片用 WebP 编码：先将超大原图缩放到最大边 240，再走 {@link #toWebPForBigCard(byte[])}
     * 尽量保持 >= 20KB（触发分片传输）且 <= maxBytes（适配 Binder IPC）。
     */
    static byte[] encodeProductWebpForCard(byte[] rawPng, int maxBytes) {
        if (rawPng == null || rawPng.length == 0) {
            return null;
        }
        byte[] source = scalePngIfLarger(rawPng, 260, 240);
        if (source == null) {
            source = rawPng;
        }
        byte[] webp = toWebPForBigCard(source);
        if (webp != null && webp.length <= maxBytes) {
            return webp;
        }
        return toWebP(source, maxBytes);
    }

    /** 生成 D19 静态 PNG（供 {@code aod-static-image} 与非 WebP 手表兜底）。 */
    static byte[] scaleProductStaticPng(byte[] rawPng, int maxSide, int maxBytes) {
        if (rawPng == null || rawPng.length == 0) {
            return null;
        }
        int side = maxSide > 0 ? maxSide : 130;
        for (int round = 0; round < 3; round++) {
            final byte[] scaled = scalePngIfLarger(rawPng, side, side);
            if (scaled != null && scaled.length > 0 && scaled.length <= maxBytes) {
                return scaled;
            }
            side = Math.max(48, (side * 3) / 4);
        }
        return scalePngIfLarger(rawPng, 48, 48);
    }

    private static byte[] scalePngIfLarger(byte[] png, int thresholdSide, int targetSide) {
        Bitmap src = null;
        Bitmap scaled = null;
        try {
            src = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (src == null) {
                return null;
            }
            final int w = src.getWidth();
            final int h = src.getHeight();
            final int maxSide = Math.max(w, h);
            if (maxSide <= 0) {
                return null;
            }
            if (maxSide <= thresholdSide) {
                return png;
            }
            final int tw = Math.max(1, w * targetSide / maxSide);
            final int th = Math.max(1, h * targetSide / maxSide);
            scaled = Bitmap.createScaledBitmap(src, tw, th, true);
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                return null;
            }
            final byte[] bytes = out.toByteArray();
            return bytes.length > 0 ? bytes : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (scaled != null && scaled != src && !scaled.isRecycled()) {
                scaled.recycle();
            }
            if (src != null && !src.isRecycled()) {
                src.recycle();
            }
        }
    }

    /**
     * D19 大卡商品图专用 WebP 编码：确保输出 >= 20KB，触发 ConverterWorker 的分片传输通道。
     */
    static byte[] toWebPForBigCard(byte[] png) {
        if (png == null || png.length == 0) {
            return null;
        }
        final byte[] lossy = toWebP(png, 200000);
        if (lossy != null && lossy.length >= MIN_SPLIT_WEBP_BYTES) {
            return lossy;
        }
        Bitmap bmp = null;
        try {
            bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp == null) {
                return lossy;
            }
            final Bitmap.CompressFormat fmt = Build.VERSION.SDK_INT >= 30
                    ? Bitmap.CompressFormat.WEBP_LOSSLESS
                    : Bitmap.CompressFormat.valueOf("WEBP");
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final boolean ok = bmp.compress(fmt, 100, out);
            if (ok && out.size() > 0) {
                final byte[] lossless = out.toByteArray();
                return (lossy != null && lossy.length > lossless.length) ? lossy : lossless;
            }
        } catch (Throwable t) {
            Log.d(TAG, "[PICKUP] toWebPForBigCard lossless failed: " + t.getClass().getSimpleName());
        } finally {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
        return lossy;
    }

    private static byte[] toWebP(byte[] png, int maxBytes) {
        Bitmap bmp = null;
        try {
            bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp == null) {
                return null;
            }
            final Bitmap.CompressFormat fmt = Build.VERSION.SDK_INT >= 30
                    ? Bitmap.CompressFormat.WEBP_LOSSY
                    : Bitmap.CompressFormat.valueOf("WEBP");
            final int[] qualities = {92, 80, 65, 50, 35};
            int scaleDiv = 1;
            for (int round = 0; round < 3; round++) {
                final Bitmap work = (scaleDiv == 1) ? bmp : Bitmap.createScaledBitmap(
                        bmp, Math.max(1, bmp.getWidth() / scaleDiv),
                        Math.max(1, bmp.getHeight() / scaleDiv), true);
                try {
                    for (int q : qualities) {
                        final ByteArrayOutputStream out = new ByteArrayOutputStream();
                        if (!work.compress(fmt, q, out)) {
                            continue;
                        }
                        final byte[] bytes = out.toByteArray();
                        if (bytes.length <= maxBytes) {
                            return bytes;
                        }
                    }
                } finally {
                    if (work != bmp && !work.isRecycled()) {
                        work.recycle();
                    }
                }
                scaleDiv *= 2;
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    /** 给 PNG 中心像素写入 16-bit 不可见微扰，保证每次重推的 MD5 不同。 */
    static byte[] pngWithNonce(byte[] png, int nonce) {
        if (png == null || png.length == 0 || nonce == 0) {
            return png;
        }
        Bitmap src = null;
        Bitmap out = null;
        try {
            src = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (src == null) {
                return png;
            }
            final int w = src.getWidth();
            final int h = src.getHeight();
            out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            final Canvas c = new Canvas(out);
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(src, 0f, 0f, p);
            final int cx = w / 2;
            final int cy = h / 2;
            if (w >= 10) {
                final int startX = cx - 4;
                for (int k = 0; k < 8; k++) {
                    final int px = out.getPixel(startX + k, cy);
                    final int bits = (nonce >>> (k * 2)) & 0x03;
                    out.setPixel(startX + k, cy, (px & 0xFFFFFFFC) | bits);
                }
            } else {
                final int orig = out.getPixel(cx, cy);
                out.setPixel(cx, cy, (orig & 0xFFFFFFFC) | (nonce & 0x03));
            }
            final ByteArrayOutputStream os = new ByteArrayOutputStream();
            out.compress(Bitmap.CompressFormat.PNG, 100, os);
            return os.toByteArray();
        } catch (Throwable ignored) {
            return png;
        } finally {
            if (out != null && !out.isRecycled()) {
                out.recycle();
            }
            if (src != null && !src.isRecycled()) {
                src.recycle();
            }
        }
    }

    /** 给 D19 WebP 两个不透明像素做不可见 RGB 低位微扰并保持 >= 20KB。 */
    static byte[] webpWithNonce(byte[] webp, int nonce) {
        if (webp == null || webp.length == 0 || nonce == 0) {
            return webp;
        }
        Bitmap src = null;
        Bitmap out = null;
        try {
            src = BitmapFactory.decodeByteArray(webp, 0, webp.length);
            if (src == null) {
                return webp;
            }
            final int w = src.getWidth();
            final int h = src.getHeight();
            if (w < 2 || h < 1) {
                return webp;
            }
            out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            final Canvas c = new Canvas(out);
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(src, 0f, 0f, p);

            final int cx = w / 2;
            final int cy = h / 2;
            int x0 = cx;
            int y0 = cy;
            int x1 = Math.min(w - 1, cx + 1);
            int y1 = cy;
            if ((out.getPixel(x0, y0) >>> 24) < 0xFF) {
                int found = 0;
                for (int dy = -16; dy <= 16 && found < 2; dy++) {
                    final int py = cy + dy;
                    if (py < 0 || py >= h) {
                        continue;
                    }
                    for (int dx = -16; dx <= 16 && found < 2; dx++) {
                        final int px = cx + dx;
                        if (px < 0 || px >= w) {
                            continue;
                        }
                        if ((out.getPixel(px, py) >>> 24) == 0xFF) {
                            if (found == 0) {
                                x0 = px;
                                y0 = py;
                            } else if (px != x0 || py != y0) {
                                x1 = px;
                                y1 = py;
                            }
                            found++;
                        }
                    }
                }
            }
            int nz = nonce & 0xFFF;
            if (nz == 0) {
                nz = 1;
            }
            final int b0 = nz & 0x3F;
            final int b1 = (nz >>> 6) & 0x3F;
            final int orig0 = out.getPixel(x0, y0);
            final int delta0 = ((b0 & 0x30) << 12) | ((b0 & 0x0C) << 6) | (b0 & 0x03);
            out.setPixel(x0, y0, orig0 ^ delta0);
            if (b1 != 0 && (x1 != x0 || y1 != y0)) {
                final int orig1 = out.getPixel(x1, y1);
                final int delta1 = ((b1 & 0x30) << 12) | ((b1 & 0x0C) << 6) | (b1 & 0x03);
                out.setPixel(x1, y1, orig1 ^ delta1);
            }
            final Bitmap.CompressFormat fmt = Build.VERSION.SDK_INT >= 30
                    ? Bitmap.CompressFormat.WEBP_LOSSLESS
                    : Bitmap.CompressFormat.valueOf("WEBP");
            final ByteArrayOutputStream os = new ByteArrayOutputStream();
            final boolean ok = out.compress(fmt, 100, os);
            final byte[] result = ok ? os.toByteArray() : null;
            return (result != null && result.length >= MIN_SPLIT_WEBP_BYTES) ? result : webp;
        } catch (Throwable ignored) {
            return webp;
        } finally {
            if (out != null && !out.isRecycled()) {
                out.recycle();
            }
            if (src != null && !src.isRecycled()) {
                src.recycle();
            }
        }
    }
}
