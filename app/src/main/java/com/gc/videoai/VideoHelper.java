package com.gc.videoai;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;

public class VideoHelper {
    public static File saveToMovies(Context ctx, File src) throws Exception {
        String name = "GC_AI_" + System.currentTimeMillis() + ".mp4";
        File outDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "GCVideoAI");
        if (!outDir.exists()) outDir.mkdirs();
        File dest = new File(outDir, name);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
            cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            cv.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/GCVideoAI");
            Uri uri = ctx.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
            try (OutputStream os = ctx.getContentResolver().openOutputStream(uri); FileInputStream fis = new FileInputStream(src)) {
                int len;
                while ((len = fis.read()) != -1) os.write(len);
            }
        } else {
            try (OutputStream os = new FileOutputStream(dest); FileInputStream fis = new FileInputStream(src)) {
                int len;
                while ((len = fis.read()) != -1) os.write(len);
            }
        }
        return dest;
    }

    public static byte[] getI420(int width, int height, Bitmap scaled) {
        int[] argb = new int[width * height];
        scaled.getPixels(argb, 0, width, 0, 0, width, height);
        int frameSize = width * height;
        byte[] yuv = new byte[frameSize * 3 / 2];
        int yIndex = 0, uIndex = frameSize, vIndex = frameSize + (frameSize / 4), index = 0;
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                int R = (argb[index] & 0xff0000) >> 16;
                int G = (argb[index] & 0xff00) >> 8;
                int B = (argb[index] & 0xff);
                yuv[yIndex++] = (byte) Math.max(0, Math.min(255, ((66 * R + 129 * G + 25 * B + 128) >> 8) + 16));
                if (j % 2 == 0 && index % 2 == 0) {
                    yuv[uIndex++] = (byte) Math.max(0, Math.min(255, ((-38 * R - 74 * G + 112 * B + 128) >> 8) + 128));
                    yuv[vIndex++] = (byte) Math.max(0, Math.min(255, ((112 * R - 94 * G - 18 * B + 128) >> 8) + 128));
                }
                index++;
            }
        }
        return yuv;
    }
}
