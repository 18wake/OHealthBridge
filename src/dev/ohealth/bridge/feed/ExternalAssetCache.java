package dev.ohealth.bridge.feed;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded LRU cache resolving content-addressed PNG assets from {@code content://dev.miums.provider.feed/asset/<hash>}.
 */
public final class ExternalAssetCache {

    private static final int MAX_ENTRIES = 48;
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_RAW_READ_BYTES = 512 * 1024;
    private static final int PASSTHROUGH_PNG_MAX_BYTES = 64 * 1024;
    private static final int MAX_ICON_PX = 128;

    private static final byte[] PNG_MAGIC = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private final LinkedHashMap<String, byte[]> mCache =
            new LinkedHashMap<String, byte[]>(16, 0.75f, true);
    private int mTotalBytes;

    public Map<String, byte[]> resolveAssets(Context ctx, FeedEnvelope env) {
        if (ctx == null || env == null || env.assets.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, byte[]> out = new LinkedHashMap<String, byte[]>();
        for (Map.Entry<String, FeedEnvelope.AssetRef> e : env.assets.entrySet()) {
            String slot = e.getKey();
            FeedEnvelope.AssetRef ref = e.getValue();
            if (slot == null || slot.isEmpty() || ref == null || ref.hash.isEmpty()) {
                continue;
            }
            byte[] png = getOrFetch(ctx, ref);
            if (png != null && png.length > 0) {
                out.put(slot, png);
            }
        }
        return out;
    }

    public synchronized void clear() {
        mCache.clear();
        mTotalBytes = 0;
    }

    private byte[] getOrFetch(Context ctx, FeedEnvelope.AssetRef ref) {
        synchronized (this) {
            byte[] hit = mCache.get(ref.hash);
            if (hit != null) {
                return hit;
            }
        }
        String uriStr = ref.uri;
        if (uriStr == null || !uriStr.startsWith(FeedProtocolV1.URI_ASSET_PREFIX)) {
            return null;
        }
        byte[] raw = readBounded(ctx, Uri.parse(uriStr));
        if (raw == null || raw.length == 0) {
            return null;
        }
        byte[] normalized = normalizeToPng(raw);
        if (normalized == null || normalized.length == 0) {
            return null;
        }
        synchronized (this) {
            byte[] prev = mCache.put(ref.hash, normalized);
            if (prev != null) {
                mTotalBytes -= prev.length;
            }
            mTotalBytes += normalized.length;
            Iterator<Map.Entry<String, byte[]>> it = mCache.entrySet().iterator();
            while (it.hasNext() && (mCache.size() > MAX_ENTRIES || mTotalBytes > MAX_BYTES)) {
                Map.Entry<String, byte[]> ev = it.next();
                mTotalBytes -= ev.getValue().length;
                it.remove();
            }
        }
        return normalized;
    }

    private static byte[] readBounded(Context ctx, Uri uri) {
        ParcelFileDescriptor pfd = null;
        InputStream in = null;
        try {
            pfd = ctx.getContentResolver().openFileDescriptor(uri, "r");
            if (pfd == null) {
                return null;
            }
            in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
            pfd = null; // owned by AutoCloseInputStream
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n == 0) {
                    continue;
                }
                total += n;
                if (total > MAX_RAW_READ_BYTES) {
                    return null;
                }
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static byte[] normalizeToPng(byte[] raw) {
        if (raw.length <= PASSTHROUGH_PNG_MAX_BYTES && isPng(raw)) {
            return raw;
        }
        Bitmap bmp = null;
        Bitmap scaled = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            if (maxDim <= 0) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            int sample = 1;
            while (maxDim / sample > MAX_ICON_PX * 2) {
                sample *= 2;
            }
            opts.inSampleSize = sample;
            bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
            if (bmp == null) {
                return null;
            }
            Bitmap outBmp = bmp;
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int largest = Math.max(w, h);
            if (largest > MAX_ICON_PX) {
                int tw = Math.max(1, (int) Math.round((double) w * MAX_ICON_PX / largest));
                int th = Math.max(1, (int) Math.round((double) h * MAX_ICON_PX / largest));
                scaled = Bitmap.createScaledBitmap(bmp, tw, th, true);
                if (scaled != null) {
                    outBmp = scaled;
                }
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (!outBmp.compress(Bitmap.CompressFormat.PNG, 100, bos)) {
                return null;
            }
            byte[] encoded = bos.toByteArray();
            return encoded.length <= MAX_RAW_READ_BYTES ? encoded : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (scaled != null && scaled != bmp && !scaled.isRecycled()) {
                scaled.recycle();
            }
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
        }
    }

    private static boolean isPng(byte[] data) {
        if (data.length < PNG_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < PNG_MAGIC.length; i++) {
            if (data[i] != PNG_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }
}
