/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.os.Bundle;
import android.os.Parcelable;

import java.lang.reflect.Constructor;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.ohealth.bridge.Xp;

final class FluidCardPayload {
    static final String NOTIFY_LEVEL_KEY = "ohealth_bridge_focus_notify_level";
    private static final String DEFAULT_C = "DEFAULT_C";

    private FluidCardPayload() {
    }

    static Bundle build(String pkg, String title, String text,
                                      FluidTemplateSpec spec, int sbnId, int notifyLevel) {
        final Bundle fluidData = new Bundle();
        fluidData.putString("KEY_DATA_SOURCE_PKG", pkg);

        // 1) 模板类型 KEY_TYPES
        fluidData.putString("KEY_TYPES", spec.keyTypes);

        // 2) 文本槽位 fluid_texts（支持 spans 富文本标签）
        final ArrayList<Bundle> textItems = new ArrayList<>(spec.texts.size() + 1);
        for (FluidTemplateSpec.TextItem item : spec.texts) {
            textItems.add(textItem(item));
        }
        if (textItems.isEmpty()) {
            textItems.add(simpleTextItem("B1", title == null || title.isEmpty() ? pkg : title, -1));
        }
        fluidData.putParcelableArrayList("fluid_texts", textItems);

        // 3) 图片槽位 fluid_images（含 D12 进度图标；详细弧形视窗 A 不再自动回填应用 logo，
        //    仅由场景按需显式指定（如导航转向箭头），收起后的简略视窗继续通过 A1 展示应用 logo）
        final ArrayList<Bundle> imageItems = new ArrayList<>(spec.images.size() + 1);
        for (FluidTemplateSpec.ImageItem img : spec.images) {
            final Bundle item = imageItem(img.level, img.bytes, img.square, md5Hex(img.bytes));
            if (img.webpBytes != null && img.webpMd5 != null && !img.webpMd5.isEmpty()) {
                item.putString("webp_md5", img.webpMd5);
                item.putByteArray("webp_bytes", img.webpBytes);
                item.putInt("webp_max_width", img.webpMaxWidth > 0 ? img.webpMaxWidth : 130);
            }
            imageItems.add(item);
        }
        if (spec.process != null && spec.process.d12Bytes != null && spec.process.d12Bytes.length > 0) {
            final String d12Md5 = md5Hex(spec.process.d12Bytes);
            imageItems.add(imageItem("D12", spec.process.d12Bytes, false, d12Md5));
            fluidData.putString("KEY_D12_IMAGE", d12Md5);
        }
        if (!imageItems.isEmpty()) {
            fluidData.putParcelableArrayList("fluid_images", imageItems);
        }

        // 4) 卡片背景渐变色 F1_COLOR / F1_COLOR_START / F1_COLOR_END
        if (spec.bgColor != 0) {
            fluidData.putInt("F1_COLOR", spec.bgColor);
        }
        if (spec.bgColorStart != 0 && spec.bgColorEnd != 0) {
            fluidData.putInt("F1_COLOR_START", spec.bgColorStart);
            fluidData.putInt("F1_COLOR_END", spec.bgColorEnd);
        }

        // 5) 2/3 段通用进度条（外卖 / 快递 / 打车 / 骑行）
        //    注意：ConverterWorker (jg0.f) 对 BG_COLOR / F_COLOR 调用 Integer.parseInt(String)，
        //    必须写十进制 ARGB 整数字符串（如 "-12032"），写 "#RRGGBB" 会抛 NumberFormatException 导致进度条丢失！
        if (spec.process != null) {
            final FluidTemplateSpec.ProcessSpec p = spec.process;
            fluidData.putString("ALL_STEPS", String.valueOf(p.allSteps));
            fluidData.putString("CURRENT_STEP", String.valueOf(p.currentStep));
            fluidData.putString("PERCENT", String.valueOf(p.percent));
            fluidData.putString("BG_COLOR", String.valueOf(p.bgColorInt));
            fluidData.putString("F_COLOR", String.valueOf(p.foreColorInt));
            if (p.d13Nodes != null && p.d13Nodes.length > 0) {
                fluidData.putStringArray("KEY_D13_NODES", p.d13Nodes);
            }
        }

        // 6) 公交 / 地铁多站进度条
        if (spec.transitProcess != null) {
            final FluidTemplateSpec.TransitProcessSpec tp = spec.transitProcess;
            fluidData.putStringArray("key_process_transit_node_names", tp.nodeNames);
            fluidData.putIntArray("key_process_transit_node_colors", tp.nodeColors);
            fluidData.putBooleanArray("key_process_transit_node_transfer", tp.nodeTransfers);
            fluidData.putIntArray("key_process_transit_node_types", tp.nodeTypes);
            fluidData.putInt("key_process_transit_cur_index", tp.curIndex);
            fluidData.putBoolean("key_process_transit_is_current", tp.isCurrent);
            fluidData.putBoolean("key_process_transit_is_transfer_line", tp.isTransferLine);
            putTransitProcessBean(fluidData, tp);
        }

        // 7) 震动档位 & 展开页保活标记：
        //    手表端 La8/f#invoke 实测：
        //    - notifyLevel (Lb6/c->d)：决定是否主动弹卡并震动（0=静默刷新，1=弹卡+震动）；
        //    - forceShow (Lb6/c->p = KEY_NOTIFY_FORCE_SHOW)：在 notifyLevel==0 静默刷新时，
        //      若 forceShow==false，手表会直接调用 Le6/m#n() (removeFluidView) 把当前展开的完整流体云退回桌面；
        //      只有 forceShow==true 才会跳过 removeFluidView 并走 Le6/m#s() 原地刷新内容（且不震动不弹卡）。
        fluidData.putInt(NOTIFY_LEVEL_KEY, notifyLevel);
        fluidData.putBoolean("KEY_NOTIFY_FORCE_SHOW", true);

        // 8) 旧协议扁平键 + DEFAULT_C 兜底
        final String titleSafe = title == null ? "" : title;
        final String textSafe = text == null ? "" : text;
        final String defC = !spec.defaultC.isEmpty() ? spec.defaultC
                : (!titleSafe.isEmpty() ? titleSafe : pkg);
        fluidData.putString(DEFAULT_C, defC);
        if (!spec.legacyB1.isEmpty()) {
            fluidData.putString("B1", spec.legacyB1);
        } else if (!titleSafe.isEmpty()) {
            fluidData.putString("B1", titleSafe);
        }
        if (!spec.legacyC1.isEmpty()) {
            fluidData.putString("C1", spec.legacyC1);
        } else if (!textSafe.isEmpty()) {
            fluidData.putString("C1", textSafe);
        }
        if (!spec.legacyC2.isEmpty()) {
            fluidData.putString("C2", spec.legacyC2);
        }
        if (!spec.indicatorText.isEmpty()) {
            fluidData.putString("B", spec.indicatorText);
        }
        if (!spec.indicatorRightText.isEmpty()) {
            fluidData.putString("B0", spec.indicatorRightText);
            if (spec.indicatorRightColor != 0) {
                fluidData.putInt("B0_COLOR", spec.indicatorRightColor);
            }
        }
        if (spec.countDownTargetMs > 0L) {
            fluidData.putLong("KEY_COUNT_TIME", spec.countDownTargetMs);
            fluidData.putBoolean("KEY_COUNT_TIME_START", spec.countDownStart);
        }

        final Bundle extras = new Bundle();
        extras.putString("sbn_package", pkg);
        extras.putString("sbn_title", titleSafe);
        extras.putString("sbn_text", textSafe);
        extras.putInt("sbn_id", sbnId);
        extras.putBundle("fluid_data", fluidData);

        return extras;
    }

    private static Bundle textItem(FluidTemplateSpec.TextItem item) {
        final Bundle b = simpleTextItem(item.level, item.text, item.color);
        b.putInt("bg_color", item.bgColor);
        if (item.spans != null && !item.spans.isEmpty()) {
            final ArrayList<Bundle> spanBundles = new ArrayList<>(item.spans.size());
            for (FluidTemplateSpec.SpanItem sp : item.spans) {
                final Bundle sb = new Bundle();
                sb.putString("text", sp.text);
                sb.putInt("color", sp.color);
                sb.putInt("bg_color", sp.bgColor);
                spanBundles.add(sb);
            }
            b.putParcelableArrayList("spans", spanBundles);
        }
        return b;
    }

    private static Bundle simpleTextItem(String level, String content, int color) {
        final Bundle item = new Bundle();
        item.putString("level", level);
        item.putString("text", content == null ? "" : content);
        item.putInt("color", color);
        item.putInt("bg_color", 0);
        return item;
    }

    private static Bundle imageItem(String level, byte[] bytes, boolean square, String md5) {
        final Bundle item = new Bundle();
        item.putString("level", level);
        item.putByteArray("bytes", bytes);
        item.putBoolean("square", square);
        if (md5 != null && !md5.isEmpty()) {
            item.putString("md5", md5);
        }
        return item;
    }

    static String md5Hex(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        try {
            final byte[] digest = MessageDigest.getInstance("MD5").digest(data);
            final StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static void putTransitProcessBean(Bundle fluidData, FluidTemplateSpec.TransitProcessSpec tp) {
        if (tp == null || tp.nodeNames == null || tp.nodeNames.length == 0) {
            return;
        }
        try {
            final Class<?> processCls = Xp.findClass(
                    "com.heytap.health.watch.notification.impl.fluid.TransitProcessBean");
            final Class<?> nodeCls = Xp.findClass(
                    "com.heytap.health.watch.notification.impl.fluid.TransitNodeBean");
            final Constructor<?> nodeCtor = nodeCls.getConstructor(
                    String.class, int.class, int.class, int.class, boolean.class, List.class);
            final Constructor<?> processCtor = processCls.getConstructor(
                    boolean.class, boolean.class, List.class, List.class);
            final List<Object> nodes = new ArrayList<>(tp.nodeNames.length);
            for (int i = 0; i < tp.nodeNames.length; i++) {
                final String name = tp.nodeNames[i] == null ? "" : tp.nodeNames[i];
                final int color = (tp.nodeColors != null && i < tp.nodeColors.length)
                        ? tp.nodeColors[i] : 0;
                final int nodeType = (tp.nodeTypes != null && i < tp.nodeTypes.length)
                        ? tp.nodeTypes[i] : 0;
                final boolean isTerminal = (tp.nodeTransfers != null && i < tp.nodeTransfers.length)
                        ? tp.nodeTransfers[i] : (i == tp.nodeNames.length - 1);
                nodes.add(nodeCtor.newInstance(
                        name, color, color, nodeType, isTerminal, Collections.emptyList()));
            }
            final Object bean = processCtor.newInstance(
                    tp.isCurrent, tp.isTransferLine, nodes, Collections.emptyList());
            if (bean instanceof Parcelable) {
                fluidData.putParcelable("key_process_transit", (Parcelable) bean);
            }
        } catch (Throwable ignored) {
        }
    }
}
