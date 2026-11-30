package com.gc.videoai;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Iterator;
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

            int width = isShorts ? 540 : 960;
            int height = isShorts ? 960 : 540;
            int fps = 20;

            cb.onProgress(5, "AI Voice Engine tayyar ho raha hai...");
            CountDownLatch ttsInit = new CountDownLatch(1);
            final TextToSpeech[] ttsHolder = new TextToSpeech[1];
            ttsHolder[0] = new TextToSpeech(ctx, status -> ttsInit.countDown());
            ttsInit.await(5, TimeUnit.SECONDS);
            TextToSpeech tts = ttsHolder[0];
            tts.setLanguage(isHindi ? new Locale("hi", "IN") : Locale.US);

            File rawVideo = new File(ctx.getCacheDir(), "raw_" + System.currentTimeMillis() + ".mp4");
            MediaMuxer muxer = new MediaMuxer(rawVideo.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            MediaFormat format = MediaFormat.createVideoFormat("video/avc", width, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 2000000);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

            MediaCodec encoder = MediaCodec.createEncoderByType("video/avc");
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();
            int trackIdx = -1;
            boolean muxerStarted = false;
            long ptsUsec = 0;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setColor(Color.WHITE);
            textPaint.setTextSize(isShorts ? 32f : 30f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setShadowLayer(6f, 2f, 2f, Color.BLACK);

            Paint bgPaint = new Paint();
            bgPaint.setColor(Color.argb(180, 0, 0, 0));

            List<File> wavFiles = new ArrayList<>();
            List<Double> durations = new ArrayList<>();

            for (int i = 0; i < scenes.size(); i++) {
                String line = scenes.get(i);
                cb.onProgress(10 + (int) ((i / (float) scenes.size()) * 75), "Scene " + (i + 1) + "/" + scenes.size() + " ban raha hai...");

                File wav = new File(ctx.getCacheDir(), "v_" + i + ".wav");
                if (wav.exists()) wav.delete();
                CountDownLatch latch = new CountDownLatch(1);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) {}
                    @Override public void onDone(String id) { latch.countDown(); }
                    @Override public void onError(String id) { latch.countDown(); }
                });
                tts.synthesizeToFile(line, null, wav, "u_" + i);
                latch.await(15, TimeUnit.SECONDS);

                double sec = (wav.exists() && wav.length() > 1000) ? Math.max(2.5, wav.length() / 32000.0) : 3.5;
                wavFiles.add(wav);
                durations.add(sec);
                int frames = (int) (sec * fps);

                Bitmap bmp = fetchFreeImage(line, width, height, i);
                if (bmp == null) bmp = createFallbackBg(width, height, i);

                Bitmap frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(frame);

                for (int f = 0; f < frames; f++) {
                    float scale = 1.0f + (0.08f * (f / (float) frames));
                    int sw = (int) (width * scale), sh = (int) (height * scale);
                    canvas.drawBitmap(bmp, null, new Rect((width - sw) / 2, (height - sh) / 2, (width + sw) / 2, (height + sh) / 2), null);

                    float boxTop = height - (isShorts ? 220 : 130);
                    canvas.drawRect(25, boxTop, width - 25, boxTop + 95, bgPaint);
                    String disp = line.length() > 45 ? line.substring(0, 42) + "..." : line;
                    canvas.drawText(disp, width / 2f, boxTop + 58, textPaint);

                    byte[] yuv = VideoHelper.getI420(width, height, frame);
                    int inIdx = encoder.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = encoder.getInputBuffer(inIdx);
                        inBuf.clear();
                        inBuf.put(yuv);
                        encoder.queueInputBuffer(inIdx, 0, yuv.length, ptsUsec, 0);
                        ptsUsec += (1000000L / fps);
                    }
                    int outIdx = encoder.dequeueOutputBuffer(info, 10000);
                    while (outIdx >= 0) {
                        ByteBuffer outBuf = encoder.getOutputBuffer(outIdx);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                        if (info.size > 0) {
                            if (!muxerStarted) {
                                trackIdx = muxer.addTrack(encoder.getOutputFormat());
                                muxer.start();
                                muxerStarted = true;
                            }
                            outBuf.position(info.offset);
                            outBuf.limit(info.offset + info.size);
                            muxer.writeSampleData(trackIdx, outBuf, info);
                        }
                        encoder.releaseOutputBuffer(outIdx, false);
                        outIdx = encoder.dequeueOutputBuffer(info, 0);
                    }
                }
                bmp.recycle();
                frame.recycle();
            }
            int inIdx = encoder.dequeueInputBuffer(10000);
            if (inIdx >= 0) encoder.queueInputBuffer(inIdx, 0, 0, ptsUsec, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            encoder.stop();
            encoder.release();
            if (muxerStarted) { muxer.stop(); muxer.release(); }
            tts.shutdown();

            cb.onProgress(90, "Audio joda ja raha hai...");
            File finalVid = new File(ctx.getCacheDir(), "gc_out_" + System.currentTimeMillis() + ".mp4");
            boolean ok = mergeAudio(rawVideo, wavFiles, durations, finalVid);
            File saved = VideoHelper.saveToMovies(ctx, ok ? finalVid : rawVideo);
            cb.onProgress(100, "Complete!");
            cb.onComplete(saved);
        } catch (Exception e) {
            cb.onError("Error: " + e.getMessage());
        }
    }
    private static String getKeywords(String line) {
        String s = line.toLowerCase();
        if (s.contains("raja") || s.contains("king")) return "indian royal king palace";
        if (s.contains("rani") || s.contains("queen")) return "indian royal queen palace";
        if (s.contains("mahal") || s.contains("palace")) return "royal palace fort";
        if (s.contains("jungle") || s.contains("forest")) return "dense green forest";
        if (s.contains("shikar") || s.contains("sikar")) return "forest horse rider";
        if (s.contains("gaon") || s.contains("village")) return "indian village nature";
        if (s.contains("pyar") || s.contains("love")) return "romantic couple sunset";
        String clean = s.replaceAll("[^a-zA-Z0-9 ]", "").trim();
        return clean.isEmpty() ? "scenic nature landscape" : clean;
    }

      private static Bitmap fetchFreeImage(String prompt, int w, int h, int idx) {
        String q = getKeywords(prompt);
        // 1. Wikipedia PageImages API (Fast & Reliable)
        try {
 String host = "https://" + "en.wikipedia.org" + "/w/api.php";
String api = host + "?action=query&generator=search&gsrsearch=" + URLEncoder.encode(q, "UTF-8") + "&gsrlimit=6&prop=pageimages&piprop=thumbnail&pithumbsize=800&format=json";

            HttpURLConnection c = (HttpURLConnection) new URL(api).openConnection();
            c.setRequestProperty("User-Agent", "GCVideoAI/1.0 (https://github.com; contact@gcvideoai.app)");
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            if (c.getResponseCode() == 200) {
                BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String l;
                while ((l = br.readLine()) != null) sb.append(l);
                br.close();

                JSONObject json = new JSONObject(sb.toString());
                if (json.has("query")) {
                    JSONObject pages = json.getJSONObject("query").getJSONObject("pages");
                    List<String> urls = new ArrayList<>();
                    Iterator<String> it = pages.keys();
                    while (it.hasNext()) {
                        JSONObject p = pages.getJSONObject(it.next());
                        if (p.has("thumbnail")) {
                            String src = p.getJSONObject("thumbnail").optString("source", "");
                            if (!src.isEmpty()) urls.add(src);
                        }
                    }
                    if (!urls.isEmpty()) {
                        String chosen = urls.get(idx % urls.size());
                        HttpURLConnection ic = (HttpURLConnection) new URL(chosen).openConnection();
                        ic.setRequestProperty("User-Agent", "GCVideoAI/1.0 (https://github.com; contact@gcvideoai.app)");
                        ic.setConnectTimeout(15000);
                        Bitmap b = BitmapFactory.decodeStream(ic.getInputStream());
                        if (b != null) return Bitmap.createScaledBitmap(b, w, h, true);
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        // 2. Backup: Picsum Fastly CDN (100% Uptime, Real HD Photos)
        try {
            String seed = URLEncoder.encode(q.replace(" ", "_") + "_" + idx, "UTF-8");
            String picsum = "https://picsum.photos/seed/" + seed + "/" + w + "/" + h;
            HttpURLConnection c = (HttpURLConnection) new URL(picsum).openConnection();
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0");
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            if (c.getResponseCode() == 200) {
                Bitmap b = BitmapFactory.decodeStream(c.getInputStream());
                if (b != null) return Bitmap.createScaledBitmap(b, w, h, true);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    private static boolean mergeAudio(File vid, List<File> wavs, List<Double> durs, File out) {
        try {
            int sr = 16000;
            MediaFormat af = MediaFormat.createAudioFormat("audio/mp4a-latm", sr, 1);
            af.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            af.setInteger(MediaFormat.KEY_BIT_RATE, 64000);
            MediaCodec enc = MediaCodec.createEncoderByType("audio/mp4a-latm");
            enc.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();

            MediaExtractor ext = new MediaExtractor();
            ext.setDataSource(vid.getAbsolutePath());
            ext.selectTrack(0);
            MediaMuxer mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vTrack = mux.addTrack(ext.getTrackFormat(0));
            int aTrack = -1;
            boolean started = false;
            MediaCodec.BufferInfo ai = new MediaCodec.BufferInfo();
            long pts = 0;

            for (int i = 0; i < wavs.size(); i++) {
                File w = wavs.get(i);
                long target = (long) (durs.get(i) * sr * 2), written = 0;
                byte[] buf = new byte[4096];
                if (w.exists() && w.length() > 44) {
                    FileInputStream fis = new FileInputStream(w);
                    fis.skip(44);
                    int r;
                    while ((r = fis.read(buf)) != -1 && written < target) {
                        int in = enc.dequeueInputBuffer(10000);
                        if (in >= 0) {
                            ByteBuffer ib = enc.getInputBuffer(in); ib.clear(); ib.put(buf, 0, r);
                            enc.queueInputBuffer(in, 0, r, pts, 0);
                            pts += (long) ((r / 2.0) * 1000000.0 / sr); written += r;
                        }
                        int o = enc.dequeueOutputBuffer(ai, 0);
                        while (o >= 0) {
                            if (!started) { aTrack = mux.addTrack(enc.getOutputFormat()); mux.start(); started = true; }
                            ByteBuffer ob = enc.getOutputBuffer(o);
                            if ((ai.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && ai.size > 0) {
                                ob.position(ai.offset); ob.limit(ai.offset + ai.size); mux.writeSampleData(aTrack, ob, ai);
                            }
                            enc.releaseOutputBuffer(o, false); o = enc.dequeueOutputBuffer(ai, 0);
                        }
                    }
                    fis.close();
                }
                byte[] sil = new byte[4096];
                while (written < target) {
                    int tw = (int) Math.min(sil.length, target - written);
                    int in = enc.dequeueInputBuffer(10000);
                    if (in >= 0) {
                        ByteBuffer ib = enc.getInputBuffer(in); ib.clear(); ib.put(sil, 0, tw);
                        enc.queueInputBuffer(in, 0, tw, pts, 0);
                        pts += (long) ((tw / 2.0) * 1000000.0 / sr); written += tw;
                    }
                    int o = enc.dequeueOutputBuffer(ai, 0);
                    while (o >= 0) {
                        if (!started) { aTrack = mux.addTrack(enc.getOutputFormat()); mux.start(); started = true; }
                        ByteBuffer ob = enc.getOutputBuffer(o);
                        if ((ai.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && ai.size > 0) {
                            ob.position(ai.offset); ob.limit(ai.offset + ai.size); mux.writeSampleData(aTrack, ob, ai);
                        }
                        enc.releaseOutputBuffer(o, false); o = enc.dequeueOutputBuffer(ai, 0);
                    }
                }
            }
            int in = enc.dequeueInputBuffer(10000);
            if (in >= 0) enc.queueInputBuffer(in, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            enc.stop(); enc.release();
            if (!started) return false;

            ByteBuffer vb = ByteBuffer.allocate(512 * 1024);
            MediaCodec.BufferInfo vi = new MediaCodec.BufferInfo();
            while (true) {
                int sz = ext.readSampleData(vb, 0);
                if (sz < 0) break;
                vi.offset = 0; vi.size = sz; vi.presentationTimeUs = ext.getSampleTime(); vi.flags = ext.getSampleFlags();
                mux.writeSampleData(vTrack, vb, vi); ext.advance();
            }
            ext.release(); mux.stop(); mux.release();
            return true;
        } catch (Exception e) { return false; }
    }

        private static Bitmap createFallbackBg(int w, int h, int idx) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        int[] c1 = {0xFF0F2027, 0xFF1A2980, 0xFF42275A};
        int[] c2 = {0xFF2C5364, 0xFF26D0CE, 0xFF734B6D};
        Paint p = new Paint();
        p.setShader(new LinearGradient(0, 0, w, h, c1[idx % 3], c2[idx % 3], Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        return b;
    }

}
