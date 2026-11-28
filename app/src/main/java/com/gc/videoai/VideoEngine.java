package com.gc.videoai;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class VideoEngine {
    public interface Callback {
        void onProgress(int pct, String msg);
        void onComplete(File videoFile);
        void onError(String err);
    }

    public static void createVideo(Context ctx, String script, boolean isShorts, boolean isHindi, Callback cb) {
        try {
            String[] rawLines = script.split("[.\\n।]+");
            List<String> scenes = new ArrayList<>();
            for (String s : rawLines) {
                if (s.trim().length() > 2) scenes.add(s.trim());
            }
            if (scenes.isEmpty()) {
                cb.onError("Kam se kam 1 line likhein.");
                return;
            }

            int width = isShorts ? 720 : 1280;
            int height = isShorts ? 1280 : 720;
            int fps = 24;

            cb.onProgress(5, "AI Voice Engine tayyar ho raha hai...");
            CountDownLatch ttsInit = new CountDownLatch(1);
            final TextToSpeech[] ttsHolder = new TextToSpeech[1];
            ttsHolder[0] = new TextToSpeech(ctx, status -> ttsInit.countDown());
            ttsInit.await(5, TimeUnit.SECONDS);
            TextToSpeech tts = ttsHolder[0];
            tts.setLanguage(isHindi ? new Locale("hi", "IN") : Locale.US);

            File tempVideo = new File(ctx.getCacheDir(), "gc_temp_" + System.currentTimeMillis() + ".mp4");
            MediaMuxer muxer = new MediaMuxer(tempVideo.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            MediaFormat format = MediaFormat.createVideoFormat("video/avc", width, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 2500000);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

            MediaCodec encoder = MediaCodec.createEncoderByType("video/avc");
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            int trackIndex = -1;
            boolean muxerStarted = false;
            long ptsUsec = 0;
            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

            Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setColor(Color.WHITE);
            textPaint.setTextSize(isShorts ? 42f : 38f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setShadowLayer(6f, 2f, 2f, Color.BLACK);

            Paint bgPaint = new Paint();
            bgPaint.setColor(Color.argb(150, 0, 0, 0));

            for (int i = 0; i < scenes.size(); i++) {
                String line = scenes.get(i);
                int basePct = 10 + (int) ((i / (float) scenes.size()) * 80);
                cb.onProgress(basePct, "Scene " + (i + 1) + "/" + scenes.size() + ": AI Photo aur Voice ban rahi hai...");

                File wavFile = new File(ctx.getCacheDir(), "voice_" + i + ".wav");
                CountDownLatch speakLatch = new CountDownLatch(1);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) {}
                    @Override public void onDone(String id) { speakLatch.countDown(); }
                    @Override public void onError(String id) { speakLatch.countDown(); }
                });
                tts.synthesizeToFile(line, null, wavFile, "utt_" + i);
                speakLatch.await(15, TimeUnit.SECONDS);

                double sec = wavFile.exists() && wavFile.length() > 1000 ? Math.max(2.5, (wavFile.length() / 32000.0)) : 4.0;
                int totalFrames = (int) (sec * fps);

                Bitmap bmp = fetchAiImage(line, width, height);
                Bitmap frameBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(frameBmp);

                for (int f = 0; f < totalFrames; f++) {
                    float progress = f / (float) totalFrames;
                    float scale = 1.0f + (0.12f * progress);
                    canvas.drawColor(Color.BLACK);

                    if (bmp != null) {
                        int sw = (int) (width * scale);
                        int sh = (int) (height * scale);
                        int left = (width - sw) / 2;
                        int top = (height - sh) / 2;
                        canvas.drawBitmap(bmp, null, new Rect(left, top, left + sw, top + sh), null);
                    }

                    float boxTop = height - (isShorts ? 260 : 150);
                    canvas.drawRect(40, boxTop, width - 40, boxTop + 110, bgPaint);
                    String disp = line.length() > 55 ? line.substring(0, 52) + "..." : line;
                    canvas.drawText(disp, width / 2f, boxTop + 68, textPaint);

                    byte[] yuv = getNV12(width, height, frameBmp);
                    int inIdx = encoder.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = encoder.getInputBuffer(inIdx);
                        inBuf.clear();
                        inBuf.put(yuv);
                        encoder.queueInputBuffer(inIdx, 0, yuv.length, ptsUsec, 0);
                        ptsUsec += (1000000L / fps);
                    }

                    int outIdx = encoder.dequeueOutputBuffer(bufferInfo, 10000);
                    while (outIdx >= 0) {
                        ByteBuffer outBuf = encoder.getOutputBuffer(outIdx);
                        if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) bufferInfo.size = 0;
                        if (bufferInfo.size > 0) {
                            if (!muxerStarted) {
                                trackIndex = muxer.addTrack(encoder.getOutputFormat());
                                muxer.start();
                                muxerStarted = true;
                            }
                            outBuf.position(bufferInfo.offset);
                            outBuf.limit(bufferInfo.offset + bufferInfo.size);
                            muxer.writeSampleData(trackIndex, outBuf, bufferInfo);
                        }
                        encoder.releaseOutputBuffer(outIdx, false);
                        outIdx = encoder.dequeueOutputBuffer(bufferInfo, 0);
                    }
                }
                if (bmp != null) bmp.recycle();
                frameBmp.recycle();
            }

            int inIdx = encoder.dequeueInputBuffer(10000);
            if (inIdx >= 0) encoder.queueInputBuffer(inIdx, 0, 0, ptsUsec, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            encoder.stop();
            encoder.release();
            if (muxerStarted) {
                muxer.stop();
                muxer.release();
            }
            tts.shutdown();

            cb.onProgress(95, "Gallery mein save ho raha hai...");
            File saved = saveToMovies(ctx, tempVideo);
            cb.onProgress(100, "Complete!");
            cb.onComplete(saved);
        } catch (Exception e) {
            cb.onError(e.getMessage());
        }
    }

    private static Bitmap fetchAiImage(String prompt, int w, int h) {
        try {
            String enc = URLEncoder.encode(prompt + ", cinematic, high quality, 4k", "UTF-8");
           String urlStr = "https://pollinations.ai" + enc + "?width=" + w + "&height=" + h + "&nologo=true";
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            InputStream is = conn.getInputStream();
            return BitmapFactory.decodeStream(is);
        } catch (Exception e) {
            return null;
        }
    }

    private static File saveToMovies(Context ctx, File src) throws Exception {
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
                byte[] buf = new byte[8192];
                int len;
                             while ((len = fis.read(buf)) > 0) os.write(buf, 0, len);
         }
     } else {
         try (OutputStream os = new FileOutputStream(dest); FileInputStream fis = new FileInputStream(src)) {
            byte[] buf = new byte[8192];
             int len;
             while ((len = fis.read(buf)) > 0) os.write(buf, 0, len);
         }
     }
     return dest;
 }

 private static byte[] getNV12(int width, int height, Bitmap scaled) {
     int[] argb = new int[width * height];
     scaled.getPixels(argb, 0, width, 0, 0, width, height);
     byte[] yuv = new byte[width * height * 3 / 2];
     int yIndex = 0, uvIndex = width * height, index = 0;
     for (int j = 0; j < height; j++) {
         for (int i = 0; i < width; i++) {
             int R = (argb[index] & 0xff0000) >> 16;
             int G = (argb[index] & 0xff00) >> 8;
             int B = (argb[index] & 0xff);
             int Y = ((66 * R + 129 * G + 25 * B + 128) >> 8) + 16;
             yuv[yIndex++] = (byte) Math.max(0, Math.min(255, Y));
             if (j % 2 == 0 && index % 2 == 0) {
                 int U = ((-38 * R - 74 * G + 112 * B + 128) >> 8) + 128;
                 int V = ((112 * R - 94 * G - 18 * B + 128) >> 8) + 128;
                 yuv[uvIndex++] = (byte) Math.max(0, Math.min(255, U));
                 yuv[uvIndex++] = (byte) Math.max(0, Math.min(255, V));
             }
             index++;
         }
     }
     return yuv;
 }}

