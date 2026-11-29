package com.kaogong.app;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.webkit.JavascriptInterface;

import org.json.JSONObject;

/**
 * 相册占用审计：只读统计 + 删除「本 App 自己贡献给媒体库」的图片。
 *
 * 背景：用户反馈相册被题库图片/公式图占满。App 侧代码并没有写 MediaStore，
 * 唯一可能是 WebView 长按「保存图片」或系统下载把文件落到公共目录。
 * Android 10+ 的 MediaStore 会记录 owner_package_name，可以精确判定
 * 一张相册图片是不是「这个包」写进去的 —— 这里就干这件事。
 *
 * 注意：只删 owner_package_name == 本包名 的条目，别人/系统相机的图一律不动。
 */
public class MediaAudit {

    private final Context ctx;

    public MediaAudit(Context ctx) {
        this.ctx = ctx;
    }

    private String[] projection() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return new String[]{
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH
            };
        }
        return new String[]{
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_ADDED
        };
    }

    /** 统计：返回 {"ok":true,"total":n,"owned":n,"ownedSize":bytes,"sample":[...]} */
    @JavascriptInterface
    public String audit() {
        JSONObject out = new JSONObject();
        Cursor c = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            Uri uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            String[] proj = projection();
            c = cr.query(uri, proj, null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC");
            int total = 0;
            int owned = 0;
            long ownedSize = 0;
            org.json.JSONArray sample = new org.json.JSONArray();
            String pkg = ctx.getPackageName();
            int idxId = c == null ? -1 : c.getColumnIndex(MediaStore.MediaColumns._ID);
            int idxName = c == null ? -1 : c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            int idxSize = c == null ? -1 : c.getColumnIndex(MediaStore.MediaColumns.SIZE);
            int idxOwner = c == null ? -1 : (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? c.getColumnIndex(MediaStore.MediaColumns.OWNER_PACKAGE_NAME) : -1);
            int idxPath = c == null ? -1 : (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH) : -1);
            while (c != null && c.moveToNext()) {
                total++;
                String owner = idxOwner >= 0 ? c.getString(idxOwner) : null;
                if (owner == null || !owner.equals(pkg)) continue;
                owned++;
                long size = idxSize >= 0 ? c.getLong(idxSize) : 0;
                ownedSize += size;
                if (sample.length() < 12) {
                    JSONObject o = new JSONObject();
                    o.put("id", idxId >= 0 ? c.getLong(idxId) : 0);
                    o.put("name", idxName >= 0 ? c.getString(idxName) : "");
                    o.put("size", size);
                    o.put("path", idxPath >= 0 ? c.getString(idxPath) : "");
                    sample.put(o);
                }
            }
            out.put("ok", true);
            out.put("total", total);
            out.put("owned", owned);
            out.put("ownedSize", ownedSize);
            out.put("sample", sample);
            out.put("sdk", Build.VERSION.SDK_INT);
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", String.valueOf(t.getMessage()));
            } catch (Throwable ignored) {
            }
        } finally {
            if (c != null) c.close();
        }
        return out.toString();
    }

    /** 删除本 App 贡献给媒体库的图片，返回删除条数。 */
    @JavascriptInterface
    public int clean() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0;
        int removed = 0;
        Cursor c = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            String pkg = ctx.getPackageName();
            c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.OWNER_PACKAGE_NAME},
                    null, null, null);
            int idxId = c == null ? -1 : c.getColumnIndex(MediaStore.MediaColumns._ID);
            int idxOwner = c == null ? -1 : c.getColumnIndex(MediaStore.MediaColumns.OWNER_PACKAGE_NAME);
            java.util.List<Long> ids = new java.util.ArrayList<>();
            while (c != null && c.moveToNext()) {
                String owner = idxOwner >= 0 ? c.getString(idxOwner) : null;
                if (owner != null && owner.equals(pkg)) ids.add(c.getLong(idxId));
            }
            if (c != null) { c.close(); c = null; }
            for (Long id : ids) {
                Uri u = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                try {
                    if (cr.delete(u, null, null) > 0) removed++;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return removed;
    }
}
