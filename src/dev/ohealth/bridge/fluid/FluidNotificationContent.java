/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashSet;
import java.util.Set;

final class FluidNotificationContent {
    private static final int MAX_ICON_SIZE = 96;
    private static final int MAX_TEXTS = 18;

    private FluidNotificationContent() {
    }

    static String[] text(Notification n, HyperOsFocusParser.FocusData focus) {
        Bundle b = n.extras;
        Set<String> parts = new LinkedHashSet<>();
        String title = "";
        if (focus != null) {
            title = focus.title;
            add(parts, focus.content);
            add(parts, focus.subContent);
            add(parts, focus.highlightTitle);
            add(parts, focus.highlightContent);
            for (String item : focus.rvTexts) {
                add(parts, item);
            }
        }
        if (b != null) {
            if (title.isEmpty()) {
                title = AmapFluidBridge.clean(b.getCharSequence(Notification.EXTRA_TITLE));
            }
            add(parts, b.getCharSequence(Notification.EXTRA_TEXT));
            add(parts, b.getCharSequence(Notification.EXTRA_BIG_TEXT));
            add(parts, b.getCharSequence(Notification.EXTRA_SUB_TEXT));
        }
        if (title.isEmpty() && !parts.isEmpty()) {
            title = parts.iterator().next();
        }
        parts.remove(title);
        return new String[]{title, String.join(" · ", parts)};
    }

    private static void add(Set<String> parts, CharSequence text) {
        String value = AmapFluidBridge.clean(text);
        if (!value.isEmpty() && parts.size() < MAX_TEXTS) {
            parts.add(value.length() > 200 ? value.substring(0, 200) : value);
        }
    }

    static void enrichFromFocusRemoteViews(StatusBarNotification sbn, HyperOsFocusParser.FocusData data,
                                          Context context) {
        if (context == null) {
            return;
        }
        Bundle extras = sbn.getNotification().extras;
        for (String key : HyperOsFocusParser.FOCUS_RV_KEYS) {
            Object value = extras.getParcelable(key);
            if (value instanceof RemoteViews && readRemoteViews(context, sbn.getPackageName(),
                    (RemoteViews) value, data)) {
                return;
            }
        }
    }

    static HyperOsFocusParser.FocusData ongoingContent(StatusBarNotification sbn, Context context) {
        Notification n = sbn.getNotification();
        HyperOsFocusParser.FocusData data = new HyperOsFocusParser.FocusData();
        String pkg = sbn.getPackageName();
        if (readRemoteViews(context, pkg, n.bigContentView, data)
                || readRemoteViews(context, pkg, n.contentView, data)) {
            if (!data.rvTexts.isEmpty()) {
                data.title = data.rvTexts.get(0);
            }
            return data;
        }
        return null;
    }

    private static boolean readRemoteViews(Context context, String pkg, RemoteViews views,
                                           HyperOsFocusParser.FocusData data) {
        if (views == null || !pkg.equals(views.getPackage())) {
            return false;
        }
        try {
            Context pkgCtx = context;
            try {
                pkgCtx = context.createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY);
            } catch (Throwable ignored) {
            }
            readViews(views.apply(pkgCtx, new FrameLayout(pkgCtx)), data, 0);
            return data.hasText() || data.hasProgress() || data.mainIconPng != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void readViews(View view, HyperOsFocusParser.FocusData data, int depth) {
        if (view.getVisibility() != View.VISIBLE || depth > 16 || data.rvTexts.size() >= MAX_TEXTS) {
            return;
        }
        if (view instanceof TextView) {
            String text = AmapFluidBridge.clean(((TextView) view).getText());
            if (!text.isEmpty() && !data.rvTexts.contains(text)) {
                data.rvTexts.add(text);
            }
        } else if (view instanceof ProgressBar && !data.hasProgress()) {
            ProgressBar progress = (ProgressBar) view;
            if (!progress.isIndeterminate() && progress.getMax() > 0) {
                data.progress = 100 * progress.getProgress() / progress.getMax();
            }
        } else if (view instanceof ImageView && data.mainIconPng == null) {
            Drawable image = ((ImageView) view).getDrawable();
            if (image instanceof BitmapDrawable && image.getIntrinsicWidth() >= 32) {
                data.mainIconPng = bitmapToPng(((BitmapDrawable) image).getBitmap());
            }
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                readViews(group.getChildAt(i), data, depth + 1);
            }
        }
    }

    static byte[] iconPng(Context context, Icon icon) {
        if (icon == null || icon.getType() == Icon.TYPE_URI || icon.getType() == Icon.TYPE_URI_ADAPTIVE_BITMAP) {
            return null;
        }
        try {
            return drawableToPng(icon.loadDrawable(context));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static byte[] drawableToPng(Drawable drawable) {
        if (drawable == null) {
            return null;
        }
        Bitmap bitmap = Bitmap.createBitmap(MAX_ICON_SIZE, MAX_ICON_SIZE, Bitmap.Config.ARGB_8888);
        try {
            drawable.setBounds(0, 0, MAX_ICON_SIZE, MAX_ICON_SIZE);
            drawable.draw(new Canvas(bitmap));
            return bitmapToPng(bitmap);
        } finally {
            bitmap.recycle();
        }
    }

    static byte[] bitmapToPng(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) {
            return null;
        }
        int size = Math.max(bitmap.getWidth(), bitmap.getHeight());
        Bitmap scaled = size <= MAX_ICON_SIZE ? bitmap : Bitmap.createScaledBitmap(bitmap,
                Math.max(1, bitmap.getWidth() * MAX_ICON_SIZE / size),
                Math.max(1, bitmap.getHeight() * MAX_ICON_SIZE / size), true);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.PNG, 100, bytes);
            return bytes.toByteArray();
        } finally {
            if (scaled != bitmap) {
                scaled.recycle();
            }
        }
    }
}
