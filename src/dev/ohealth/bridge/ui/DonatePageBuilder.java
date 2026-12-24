package dev.ohealth.bridge.ui;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 「捐赠与支持」二级页构建器：
 * 展示 assets/ui/donate_qr.jpg 微信赞赏码，并提供保存相册与拉起微信扫一扫。
 */
final class DonatePageBuilder {

    private static final String QR_ASSET_PATH = "ui/donate_qr.jpg";

    interface ToastCallback {
        void show(String message);
    }

    private DonatePageBuilder() {
    }

    static LinearLayout build(final Context c, final ToastCallback toast) {
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Miuix.dp(c, 58), 0, Miuix.dp(c, 42));

        TextView largeTitle = Miuix.label(c, "捐赠与支持", 31f, Miuix.textMain(c), true);
        largeTitle.setPadding(Miuix.dp(c, 24), Miuix.dp(c, 4), Miuix.dp(c, 24), Miuix.dp(c, 6));
        root.addView(largeTitle);

        TextView subtitle = Miuix.label(c, "感谢支持 OHealthBridge 持续维护", 13f, Miuix.textSub(c), false);
        subtitle.setPadding(Miuix.dp(c, 24), 0, Miuix.dp(c, 24), Miuix.dp(c, 16));
        root.addView(subtitle);

        // 主卡片：微信赞赏码
        LinearLayout card = Miuix.card(c);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(Miuix.dp(c, 18), Miuix.dp(c, 22), Miuix.dp(c, 18), Miuix.dp(c, 18));

        LinearLayout pill = new LinearLayout(c);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(Miuix.dp(c, 12), Miuix.dp(c, 4), Miuix.dp(c, 12), Miuix.dp(c, 4));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(Miuix.wechatGreenSoft());
        pillBg.setCornerRadius(Miuix.dp(c, 99));
        pill.setBackground(pillBg);
        Miuix.IconView wechatIcon = new Miuix.IconView(c, Miuix.ICON_WECHAT, Miuix.wechatGreen(), 1.8f);
        LinearLayout.LayoutParams wiLp = new LinearLayout.LayoutParams(Miuix.dp(c, 14), Miuix.dp(c, 14));
        wiLp.rightMargin = Miuix.dp(c, 6);
        pill.addView(wechatIcon, wiLp);
        pill.addView(Miuix.label(c, "微信赞赏码", 11.5f, Miuix.wechatGreen(), true));
        card.addView(pill);

        TextView heading = Miuix.label(c, "请开发者喝杯咖啡", 18f, Miuix.textMain(c), true);
        heading.setPadding(0, Miuix.dp(c, 10), 0, Miuix.dp(c, 14));
        card.addView(heading);

        // 纯白圆角框保证深色模式同样清晰可扫
        LinearLayout qrFrame = new LinearLayout(c);
        qrFrame.setGravity(Gravity.CENTER);
        qrFrame.setPadding(Miuix.dp(c, 10), Miuix.dp(c, 10), Miuix.dp(c, 10), Miuix.dp(c, 10));
        GradientDrawable frameBg = new GradientDrawable();
        frameBg.setColor(0xFFFFFFFF);
        frameBg.setCornerRadius(Miuix.dp(c, 20));
        frameBg.setStroke(Math.max(1, Miuix.dp(c, 1)), 0x10000000);
        qrFrame.setBackground(frameBg);
        qrFrame.setElevation(Miuix.dp(c, 3));

        ImageView qrImage = new ImageView(c);
        qrImage.setAdjustViewBounds(true);
        qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrImage.setContentDescription("微信赞赏码");
        Bitmap bm = loadQrBitmap(c);
        if (bm != null) {
            qrImage.setImageBitmap(bm);
        }
        int qrSize = Miuix.dp(c, 226);
        qrFrame.addView(qrImage, new LinearLayout.LayoutParams(qrSize, qrSize));
        card.addView(qrFrame, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        Button saveBtn = Miuix.primaryTintedButton(c, "保存赞赏码");
        Button scanBtn = Miuix.secondaryButton(c, "打开微信扫一扫");
        LinearLayout btnPair = Miuix.buttonPair(c, saveBtn, scanBtn);
        btnPair.setPadding(0, Miuix.dp(c, 18), 0, 0);
        card.addView(btnPair, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveQrAsync(c, toast);
            }
        });
        scanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWechatScanner(c, toast);
            }
        });
        root.addView(card);

        // 赞赏说明
        root.addView(Miuix.smallTitle(c, "赞赏说明"));
        LinearLayout noteCard = Miuix.card(c);
        noteCard.addView(Miuix.noteRow(c,
                "OHealthBridge 为免费开源项目，赞赏完全自愿，将用于测试设备与后续维护。\n如需上榜「感谢名单 · 捐赠名单」，可在赞赏备注或酷安私信留下你的昵称。"));
        root.addView(noteCard);

        return root;
    }

    private static Bitmap loadQrBitmap(Context c) {
        InputStream in = null;
        try {
            in = c.getAssets().open(QR_ASSET_PATH);
            return BitmapFactory.decodeStream(in);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void saveQrAsync(final Context c, final ToastCallback toast) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                InputStream in = null;
                OutputStream out = null;
                try {
                    in = c.getAssets().open(QR_ASSET_PATH);
                    String fileName = "OHealthBridge_donate_qr_" + System.currentTimeMillis() + ".jpg";
                    if (Build.VERSION.SDK_INT >= 29) {
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                        values.put(MediaStore.Images.Media.RELATIVE_PATH,
                                Environment.DIRECTORY_PICTURES + "/OHealthBridge");
                        ContentResolver resolver = c.getContentResolver();
                        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                        if (uri != null) {
                            out = resolver.openOutputStream(uri);
                            copyStream(in, out);
                            ok = true;
                        }
                    } else {
                        File dir = new File(Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_PICTURES), "OHealthBridge");
                        if (!dir.exists()) {
                            dir.mkdirs();
                        }
                        File dst = new File(dir, fileName);
                        out = new FileOutputStream(dst);
                        copyStream(in, out);
                        Intent scan = new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(dst));
                        c.sendBroadcast(scan);
                        ok = true;
                    }
                } catch (Throwable ignored) {
                    ok = false;
                } finally {
                    try {
                        if (in != null) in.close();
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (out != null) out.close();
                    } catch (Throwable ignored) {
                    }
                }
                if (toast != null) {
                    toast.show(ok ? "赞赏码已保存到相册" : "保存失败，请检查存储权限");
                }
            }
        }).start();
    }

    private static void copyStream(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        out.flush();
    }

    private static void openWechatScanner(Context c, ToastCallback toast) {
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName("com.tencent.mm", "com.tencent.mm.ui.LauncherUI"));
            intent.putExtra("LauncherUI.From.Scaner.Shortcut", true);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            c.startActivity(intent);
            if (toast != null) {
                toast.show("正在打开微信扫一扫…");
            }
        } catch (Throwable first) {
            try {
                Intent launch = c.getPackageManager().getLaunchIntentForPackage("com.tencent.mm");
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(launch);
                    return;
                }
            } catch (Throwable ignored) {
            }
            if (toast != null) {
                toast.show("未检测到微信，可先保存赞赏码");
            }
        }
    }
}
