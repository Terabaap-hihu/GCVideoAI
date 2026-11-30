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
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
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
import java.util.concurrent.atomic.AtomicReference;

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
            AtomicReference<TextToSpeech> ttsRef = new AtomicReference<>();
            new Handler(Looper.getMainLooper()).post(() -> {
                TextToSpeech engine = new TextToSpeech(ctx.getApplicationContext(), status -> ttsInit.countDown());
                ttsRef.set(engine);
            });
            ttsInit.await(6, TimeUnit.SECONDS);
            TextToSpeech tts = ttsRef.get();
            if (tts != null) {
                int res = tts.setLanguage(isHindi ? new Locale("hi", "IN") : Locale.US);
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.US);
                }
                tts.setSpeechRate(0.95f);
            }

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
                cb.onProgress(10 + (int) ((i / (float) scenes.size()) * 75), "Scene " + (i + 1) + "/" + scenes.size() + ": AI Photo aur Voice ban rahi hai...");

                File wav = new File(ctx.getCacheDir(), "v_" + i + ".wav");
                if (wav.exists()) wav.delete();
                if (tts != null) {
                    CountDownLatch latch = new CountDownLatch(1);
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override public void onStart(String id) {}
                        @Override public void onDone(String id) { latch.countDown(); }
                        @Override public void onError(String id) { latch.countDown(); }
                    });
                    tts.synthesizeToFile(line, null, wav, "u_" + i);
                    latch.await(15, TimeUnit.SECONDS);
                }

                double sec = getWavDurationSec(wav);
                wavFiles.add(wav);
                durations.add(sec);
                int frames = (int) (sec * fps);

                Bitmap bmp = fetchAiStoryImage(line, width, height, i);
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
            if (tts != null) tts.shutdown();

            cb.onProgress(90, "AI Voice jodi ja rahi hai...");
            File finalVid = new File(ctx.getCacheDir(), "gc_out_" + System.currentTimeMillis() + ".mp4");
            boolean ok = mergeAudio(rawVideo, wavFiles, durations, finalVid);
            File saved = VideoHelper.saveToMovies(ctx, ok ? finalVid : rawVideo);
            cb.onProgress(100, "Complete!");
            cb.onComplete(saved);
        } catch (Exception e) {
            cb.onError("Error: " + e.getMessage());
        }
    }
    private static double getWavDurationSec(File wav) {
        if (wav == null || !wav.exists() || wav.length() < 100) return 3.5;
        try {
            MediaExtractor ext = new MediaExtractor();
            ext.setDataSource(wav.getAbsolutePath());
            MediaFormat fmt = ext.getTrackFormat(0);
            long durUs = fmt.getLong(MediaFormat.KEY_DURATION);
            ext.release();
            double sec = durUs / 1000000.0;
            return Math.max(2.5, sec + 0.4);
        } catch (Exception e) {
            return Math.max(2.5, wav.length() / 44100.0);
        }
    }

    private static String buildAiPrompt(String line) {
        String s = line.toLowerCase();
        StringBuilder sb = new StringBuilder("cinematic digital art scene, ");
        if (s.contains("raja") || s.contains("king")) sb.append("indian royal king with crown, ");
        if (s.contains("rani") || s.contains("queen")) sb.append("beautiful indian royal queen, ");
        if (s.contains("mahal") || s.contains("palace")) sb.append("grand ancient indian palace, ");
        if (s.contains("jungle") || s.contains("forest")) sb.append("mysterious dense forest, ");
        if (s.contains("shikar") || s.contains("sikar") || s.contains("hunt")) sb.append("king hunting on horse in jungle, ");
        if (s.contains("gaon") || s.contains("village")) sb.append("traditional indian village, ");
        if (s.contains("pyar") || s.contains("love")) sb.append("romantic couple sunset, ");
        if (s.contains("dhokha") || s.contains("sad") || s.contains("rona")) sb.append("heartbroken sad person in rain, ");
        if (s.contains("bhoot") || s.contains("horror")) sb.append("scary haunted ghost dark night, ");
        if (s.contains("paisa") || s.contains("money")) sb.append("gold coins treasure chest, ");

        String clean = s.replaceAll("[^a-zA-Z0-9 ]", "").trim();
        sb.append(clean);
        return sb.toString().trim();
    }

    private static Bitmap fetchAiStoryImage(String prompt, int w, int h, int idx) {
        String aiQuery = buildAiPrompt(prompt);
        // 1. Lexica AI Art Search API (No API Key Needed, Real AI Images)
        try {
            String lexicaUrl = "https://" + "lexica.art" + "/api/v1/search?q=" + URLEncoder.encode(aiQuery, "UTF-8");
            HttpURLConnection c = (HttpURLConnection) new URL(lexicaUrl).openConnection();
            c.setRequestProperty("User-Agent", "Mozilla/5.0");
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            if (c.getResponseCode() == 200) {
                BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String l;
                while ((l = br.readLine()) != null) sb.append(l);
                br.close();

                JSONObject json = new JSONObject(sb.toString());
                JSONArray images = json.getJSONArray("images");
                if (images.length() > 0) {
                    JSONObject imgObj = images.getJSONObject(idx % Math.min(images.length(), 8));
                    String imgUrl = imgObj.optString("src", imgObj.optString("srcSmall", ""));
                    if (!imgUrl.isEmpty()) {
                        HttpURLConnection ic = (HttpURLConnection) new URL(imgUrl).openConnection();
                        ic.setRequestProperty("User-Agent", "Mozilla/5.0");
                        ic.setConnectTimeout(15000);
                        InputStream is = ic.getInputStream();
                        Bitmap b = BitmapFactory.decodeStream(is);
                        is.close();
                        if (b != null) return Bitmap.createScaledBitmap(b, w, h, true);
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        // 2. Backup: Wikipedia PageImages
        try {
            String host = "https://" + "en.wikipedia.org" + "/w/api.php";
            String api = host + "?action=query&generator=search&gsrsearch=" + URLEncoder.encode(aiQuery, "UTF-8") + "&gsrlimit=5&prop=pageimages&piprop=thumbnail&pithumbsize=800&format=json";
            HttpURLConnection c = (HttpURLConnection) new URL(api).openConnection();
            c.setRequestProperty("User-Agent", "GCVideoAI/1.0 (https://github.com; contact@gcvideoai.app)");
            if (c.getResponseCode() == 200) {
                BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String l;
                while ((l = br.readLine()) != null) sb.append(l);
                br.close();
                JSONObject json = new JSONObject(sb.toString());
                if (json.has("query")) {
                    JSONObject pages = json.getJSONObject("query").getJSONObject("pages");
                    Iterator<String> it = pages.keys();
                    while (it.hasNext()) {
                        JSONObject p = pages.getJSONObject(it.next());
                        if (p.has("thumbnail")) {
                            String src = p.getJSONObject("thumbnail").optString("source", "");
                            if (!src.isEmpty()) {
                                HttpURLConnection ic = (HttpURLConnection) new URL(src).openConnection();
                                ic.setRequestProperty("User-Agent", "GCVideoAI/1.0 (https://github.com; contact@gcvideoai.app)");
                                Bitmap b = BitmapFactory.decodeStream(ic.getInputStream());
                                if (b != null) return Bitmap.createScaledBitmap(b, w, h, true);
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static boolean mergeAudio(File vid, List<File> wavs, List<Double> durs, File out) {
        try {
            int sr = 22050;
            int ch = 1;
            for (File w : wavs) {
                if (w.exists() && w.length() > 100) {
                    MediaExtractor probe = new MediaExtractor();
                    probe.setDataSource(w.getAbsolutePath());
                    MediaFormat pf = probe.getTrackFormat(0);
                    sr = pf.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    ch = pf.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    probe.release();
                    break;
                }
            }

            MediaFormat af = MediaFormat.createAudioFormat("audio/mp4a-latm", sr, ch);
            af.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            af.setInteger(MediaFormat.KEY_BIT_RATE, 96000);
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
            int bytesPerSec = sr * ch * 2;
            int silSize = 2048;
            byte[] sil = new byte[silSize];
            ByteBuffer pcmBuf = ByteBuffer.allocate(32768);

            for (int i = 0; i < wavs.size(); i++) {
                File w = wavs.get(i);
                long target = (long) (durs.get(i) * bytesPerSec);
                long written = 0;

                if (w.exists() && w.length() > 100) {
                    MediaExtractor we = new MediaExtractor();
                    we.setDataSource(w.getAbsolutePath());
                    we.selectTrack(0);
                    while (written < target) {
                        pcmBuf.clear();
                        int r = we.readSampleData(pcmBuf, 0);
                        if (r < 0) break;
                        byte[] chunk = new byte[r];
                        pcmBuf.position(0);
                        pcmBuf.get(chunk);

                        int in = enc.dequeueInputBuffer(10000);
                        if (in >= 0) {
                            ByteBuffer ib = enc.getInputBuffer(in);
                            ib.clear();
                            ib.put(chunk);
                            enc.queueInputBuffer(in, 0, r, pts, 0);
                            pts += (long) ((r / (double) bytesPerSec) * 1000000.0);
                            written += r;
                        }
                        int o = enc.dequeueOutputBuffer(ai, 0);
                        while (o >= 0) {
                            if (!started) { aTrack = mux.addTrack(enc.getOutputFormat()); mux.start(); started = true; }
                            ByteBuffer ob = enc.getOutputBuffer(o);
                            if ((ai.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && ai.size > 0) {
                                ob.position(ai.offset);
                                ob.limit(ai.offset + ai.size);
                                mux.writeSampleData(aTrack, ob, ai);
                            }
                            enc.releaseOutputBuffer(o, false);
                            o = enc.dequeueOutputBuffer(ai, 0);
                        }
                        we.advance();
                    }
                    we.release();
                }

                while (written < target) {
                    int tw = (int) Math.min(silSize, target - written);
                    int in = enc.dequeueInputBuffer(10000);
                    if (in >= 0) {
