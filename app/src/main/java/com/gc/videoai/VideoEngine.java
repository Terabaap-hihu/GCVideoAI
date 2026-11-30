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

            File rawVideoFile = new File(ctx.getCacheDir(), "raw_vid_" + System.currentTimeMillis() + ".mp4");
            MediaMuxer videoMuxer = new MediaMuxer(rawVideoFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

            MediaFormat format = MediaFormat.createVideoFormat("video/avc", width, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 2000000);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

            MediaCodec encoder = MediaCodec.createEncoderByType("video/avc");
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            int videoTrackIdx = -1;
            boolean muxerStarted = false;
            long ptsUsec = 0;
            MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();

            Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setColor(Color.WHITE);
            textPaint.setTextSize(isShorts ? 32f : 30f);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setShadowLayer(6f, 2f, 2f, Color.BLACK);

            Paint bgPaint = new Paint();
            bgPaint.setColor(Color.argb(180, 0, 0, 0));

            List<File> audioFiles = new ArrayList<>();
            List<Double> sceneDurations = new ArrayList<>();

            for (int i = 0; i < scenes.size(); i++) {
                String line = scenes.get(i);
                int basePct = 10 + (int) ((i / (float) scenes.size()) * 75);
                cb.onProgress(basePct, "Scene " + (i + 1) + "/" + scenes.size() + ": HD Photo aur Voice ban rahi hai...");

                File wavFile = new File(ctx.getCacheDir(), "voice_" + i + ".wav");
                if (wavFile.exists()) wavFile.delete();

                CountDownLatch speakLatch = new CountDownLatch(1);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) {}
                    @Override public void onDone(String id) { speakLatch.countDown(); }
                    @Override public void onError(String id) { speakLatch.countDown(); }
                });
                tts.synthesizeToFile(line, null, wavFile, "utt_" + i);
                speakLatch.await(15, TimeUnit.SECONDS);

                double sec = (wavFile.exists() && wavFile.length() > 1000) ? Math.max(2.5, (wavFile.length() / 32000.0)) : 3.5;
                audioFiles.add(wavFile);
                sceneDurations.add(sec);
                int totalFrames = (int) (sec * fps);

                Bitmap bmp = fetchFreeImage(line, width, height, i);
                if (bmp == null) bmp = createFallbackBg(width, height, i);

                Bitmap frameBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(frameBmp);

                for (int f = 0; f < totalFrames; f++) {
                    float progress = f / (float) totalFrames;
                    float scale = 1.0f + (0.08f * progress);
                    int sw = (int) (width * scale);
                    int sh = (int) (height * scale);
                    int left = (width - sw) / 2;
                    int top = (height - sh) / 2;
                    canvas.drawBitmap(bmp, null, new Rect(left, top, left + sw, top + sh), null);

                    float boxTop = height - (isShorts ? 230 : 135);
                    canvas.drawRect(25, boxTop, width - 25, boxTop + 105, bgPaint);

                    drawWrappedText(canvas, line, width / 2f, boxTop + 42, textPaint, isShorts ? 32 : 55);

                    byte[] yuv = VideoHelper.getI420(width, height, frameBmp);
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
                                videoTrackIdx = videoMuxer.addTrack(encoder.getOutputFormat());
                                videoMuxer.start();
                                muxerStarted = true;
                            }
                            outBuf.position(bufferInfo.offset);
                            outBuf.limit(bufferInfo.offset + bufferInfo.size);
                            videoMuxer.writeSampleData(videoTrackIdx, outBuf, bufferInfo);
                        }
                        encoder.releaseOutputBuffer(outIdx, false);
                        outIdx = encoder.dequeueOutputBuffer(bufferInfo, 0);
                    }
                }
                bmp.recycle();
                frameBmp.recycle();
            }

            int inIdx = encoder.dequeueInputBuffer(10000);
            if (inIdx >= 0) encoder.queueInputBuffer(inIdx, 0, 0, ptsUsec, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            encoder.stop();
            encoder.release();
            if (muxerStarted) {
                videoMuxer.stop();
                videoMuxer.release();
            }
            tts.shutdown();

            cb.onProgress(88, "AI Voice aur Video joda ja raha hai...");
            File finalVideo = new File(ctx.getCacheDir(), "gc_final_" + System.currentTimeMillis() + ".mp4");
            boolean audioMerged = mergeAudioAndVideo(rawVideoFile, audioFiles, sceneDurations, finalVideo);

            File fileToSave = audioMerged ? finalVideo : rawVideoFile;

            cb.onProgress(95, "Gallery mein save ho raha hai...");
            File saved = VideoHelper.saveToMovies(ctx, fileToSave);
            cb.onProgress(100, "Complete!");
            cb.onComplete(saved);

        } catch (Exception e) {
            e.printStackTrace();
            cb.onError("Error: " + e.getMessage());
        }
    }

    private static String extractSearchKeywords(String line) {
        String s = line.toLowerCase();
        StringBuilder kw = new StringBuilder();
        if (s.contains("raja") || s.contains("king")) kw.append("indian king royal ");
        if (s.contains("rani") || s.contains("queen")) kw.append("indian queen royal ");
        if (s.contains("mahal") || s.contains("palace")) kw.append("royal palace fort ");
        if (s.contains("jungle") || s.contains("forest")) kw.append("dense forest trees ");
        if (s.contains("shikar") || s.contains("sikar") || s.contains("hunt")) kw.append("horse rider forest ");
        if (s.contains("gaon") || s.contains("village")) kw.append("indian village nature ");
        if (s.contains("shehar") || s.contains("city")) kw.append("city skyline night ");
        if (s.contains("ladki") || s.contains("girl")) kw.append("indian woman ");
        if (s.contains("ladka") || s.contains("boy")) kw.append("young man ");
        if (s.contains("pyar") || s.contains("love")) kw.append("romantic couple sunset ");
        if (s.contains("paisa") || s.contains("money")) kw.append("gold coins treasure ");
        if (s.contains("bhoot") || s.contains("horror")) kw.append("haunted dark forest ");
        if (s.contains("shadi") || s.contains("wedding")) kw.append("indian wedding ");
        if (s.contains("mandir") || s.contains("temple")) kw.append("ancient indian temple ");

        if (kw.length() > 0) return kw.toString().trim();

        String cleaned = s.replaceAll("[^a-zA-Z0-9 ]", "").trim();
        return cleaned.isEmpty() ? "scenic landscape nature" : cleaned;
    }

    private static Bitmap fetchFreeImage(String prompt, int w, int h, int sceneIdx) {
        String query = extractSearchKeywords(prompt);

        try {
            String enc = URLEncoder.encode(query, "UTF-8");
            String wikiUrl = "https://wikimedia.org"
                    + enc + "&gsrnamespace=6&gsrlimit=5&prop=imageinfo&iiprop=url&iiurlwidth=" + Math.max(w, 800) + "&format=json";

            HttpURLConnection conn = (HttpURLConnection) new URL(wikiUrl).openConnection();
            conn.setRequestProperty("User-Agent", "GCVideoAIApp/1.0 (Android)");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);

            if (conn.getResponseCode() == 200) {
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();

                JSONObject json = new JSONObject(sb.toString());
                if (json.has("query")) {
                    JSONObject pages = json.getJSONObject("query").getJSONObject("pages");
                    List<String> imageUrls = new ArrayList<>();
                    Iterator<String> keys = pages.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        JSONObject page = pages.getJSONObject(key);
                        if (page.has("imageinfo")) {
                            JSONObject info = page.getJSONArray("imageinfo").getJSONObject(0);
                            String thumbUrl = info.optString("thumburl", info.optString("url", ""));
                            if (thumbUrl.endsWith(".jpg") || thumbUrl.endsWith(".jpeg") || thumbUrl.endsWith(".png")
                                    || thumbUrl.contains(".jpg/") || thumbUrl.contains(".png/")) {
                                imageUrls.add(thumbUrl);
                            }
                        }
                    }

                    if (!imageUrls.isEmpty()) {
                        String chosenUrl = imageUrls.get(sceneIdx % imageUrls.size());
                        HttpURLConnection imgConn = (HttpURLConnection) new URL(chosenUrl).openConnection();
                        imgConn.setRequestProperty("User-Agent", "GCVideoAIApp/1.0 (Android)");
                        imgConn.setConnectTimeout(15000);
                        imgConn.setReadTimeout(25000);
                        InputStream is = imgConn.getInputStream();
                        Bitmap raw = BitmapFactory.decodeStream(is);
                        is.close();
                        if (raw != null) return Bitmap.createScaledBitmap(raw, w, h, true);
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        try {
            String tagQuery = query.replace(" ", ",");
            String flickrUrl = "https://loremflickr.com" + w + "/" + h + "/" + URLEncoder.encode(tagQuery, "UTF-8") + "?lock=" + (sceneIdx + 10);
            HttpURLConnection conn = (HttpURLConnection) new URL(flickrUrl).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(25000);
            if (conn.getResponseCode() == 200) {
                InputStream is = conn.getInputStream();
                Bitmap raw = BitmapFactory.decodeStream(is);
                is.close();
                if (raw != null) return Bitmap.createScaledBitmap(raw, w, h, true);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        return null;
    }

    private static void drawWrappedText(Canvas canvas, String text, float x, float y, Paint paint, int maxChars) {
        if (text.length() <= maxChars) {
            canvas.drawText(text, x, y + 18, paint);
            return;
        }
        int splitIdx = text.lastIndexOf(' ', maxChars);
        if (splitIdx <= 0) splitIdx = maxChars;
        String line1 = text.substring(0, splitIdx).trim();
        String line2 = text.substring(splitIdx).trim();
        if (line2.length() > maxChars) line2 = line2.substring(0, maxChars - 3) + "...";
        canvas.drawText(line1, x, y, paint);
        canvas.drawText(line2, x, y + 40, paint);
    }

    private static boolean mergeAudioAndVideo(File videoFile, List<File> wavFiles, List<Double> durations, File outFile) {
        try {
            int sampleRate = 16000;
            int channelCount = 1;

            MediaFormat audioFormat = MediaFormat.createAudioFormat("audio/mp4a-latm", sampleRate, channelCount);
            audioFormat.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            audioFormat.setInteger(MediaFormat.KEY_BIT_RATE, 64000);

            MediaCodec audioEncoder = MediaCodec.createEncoderByType("audio/mp4a-latm");
            audioEncoder.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            audioEncoder.start();

            MediaExtractor videoExtractor = new MediaExtractor();
            videoExtractor.setDataSource(videoFile.getAbsolutePath());
            int srcVideoTrack = -1;
            MediaFormat srcVideoFormat = null;
            for (int i = 0; i < videoExtractor.getTrackCount(); i++) {
                MediaFormat f = videoExtractor.getTrackFormat(i);
                if (f.getString(MediaFormat.KEY_MIME).startsWith("video/")) {
                    srcVideoTrack = i;
                    srcVideoFormat = f;
                    break;
                }
            }
            if (srcVideoTrack == -1) return false;
            videoExtractor.selectTrack(srcVideoTrack);

            MediaMuxer muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outVideoTrack = muxer.addTrack(srcVideoFormat);

            int outAudioTrack = -1;
            boolean muxerStarted = false;
            MediaCodec.BufferInfo aInfo = new MediaCodec.BufferInfo();
            long audioPtsUs = 0;

            for (int i = 0; i < wavFiles.size(); i++) {
                File wav = wavFiles.get(i);
                long targetBytes = (long) (durations.get(i) * sampleRate * 2);
                long writtenBytes = 0;

                if (wav.exists() && wav.length() > 44) {
                    FileInputStream fis = new FileInputStream(wav);
                    fis.skip(44);
                    byte[] buf = new byte[4096];
                    int read;
                    while ((read = fis.read(buf)) != -1 && writtenBytes < targetBytes) {
                        int inIdx = audioEncoder.dequeueInputBuffer(10000);
                        if (inIdx >= 0) {
                            ByteBuffer inBuf = audioEncoder.getInputBuffer(inIdx);
                            inBuf.clear();
                            inBuf.put(buf, 0, read);
                            audioEncoder.queueInputBuffer(inIdx, 0, read, audioPtsUs, 0);
                            audioPtsUs += (long) ((read / 2.0) * 1000000.0 / sampleRate);
                            writtenBytes += read;
                        }
                        int outIdx = audioEncoder.dequeueOutputBuffer(aInfo, 0);
                        while (outIdx >= 0) {
                            if (!muxerStarted) {
                                outAudioTrack = muxer.addTrack(audioEncoder.getOutputFormat());
                                muxer.start();
                                muxerStarted = true;
                            }
                            ByteBuffer outBuf = audioEncoder.getOutputBuffer(outIdx);
                            if ((aInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && aInfo.size > 0) {
                                outBuf.position(aInfo.offset);
                                outBuf.limit(aInfo.offset + aInfo.size);
                                muxer.writeSampleData(outAudioTrack, outBuf, aInfo);
                            }
                            audioEncoder.releaseOutputBuffer(outIdx, false);
                            outIdx = audioEncoder.dequeueOutputBuffer(aInfo, 0);
                        }
                    }
                    fis.close();
                }

                byte[] silence = new byte[4096];
                while (writtenBytes < targetBytes) {
                    int toWrite = (int) Math.min(silence.length, targetBytes - writtenBytes);
                    int inIdx = audioEncoder.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = audioEncoder.getInputBuffer(inIdx);
                        inBuf.clear();
                        inBuf.put(silence, 0, toWrite);
                        audioEncoder.queueInputBuffer(inIdx, 0, toWrite, audioPtsUs, 0);
                        audioPtsUs += (long) ((toWrite / 2.0) * 1000000.0 / sampleRate);
                        writtenBytes += toWrite;
                    }
                    int outIdx = audioEncoder.dequeueOutputBuffer(aInfo, 0);
                    while (outIdx >= 0) {
                        if (!muxerStarted) {
                                outAudioTrack = muxer.addTrack(audioEncoder.getOutputFormat());
                                muxer.start();
                                muxerStarted = true;
                            }
                            ByteBuffer outBuf = audioEncoder.getOutputBuffer(outIdx);
                            if ((aInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && aInfo.size > 0) {
                                outBuf.position(aInfo.offset);
                                outBuf.limit(aInfo.offset + aInfo.size);
                                muxer.writeSampleData(outAudioTrack, outBuf, aInfo);
                            }
                            audioEncoder.releaseOutputBuffer(outIdx, false);
                            outIdx = audioEncoder.dequeueOutputBuffer(aInfo, 0);
                        }
                    }
                    fis.close();
                }

                byte[] silence = new byte[1024];
                while (writtenBytes < targetBytes) {
                    int toWrite = (int) Math.min(silence.length, targetBytes - writtenBytes);
                    int inIdx = audioEncoder.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = audioEncoder.getInputBuffer(inIdx);
                        inBuf.clear();
                        inBuf.put(silence, 0, toWrite);
                        audioEncoder.queueInputBuffer(inIdx, 0, toWrite, audioPtsUs, 0);
                        audioPtsUs += (long) ((toWrite / 2.0) * 1000000.0 / sampleRate);
                        writtenBytes += toWrite;
                    }
                    int outIdx = audioEncoder.dequeueOutputBuffer(aInfo, 0);
                    while (outIdx >= 0) {
                        if (!muxerStarted) {
                            outAudioTrack = muxer.addTrack(audioEncoder.getOutputFormat());
                            muxer.start();
                            muxerStarted = true;
                        }
                        ByteBuffer outBuf = audioEncoder.getOutputBuffer(outIdx);
                        if ((aInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && aInfo.size > 0) {
                            outBuf.position(aInfo.offset);
                            outBuf.limit(aInfo.offset + aInfo.size);
                            muxer.writeSampleData(outAudioTrack, outBuf, aInfo);
                        }
                        audioEncoder.releaseOutputBuffer(outIdx, false);
                        outIdx = audioEncoder.dequeueOutputBuffer(aInfo, 0);
                    }
                }
            }

            int inIdx = audioEncoder.dequeueInputBuffer(10000);
            if (inIdx >= 0) audioEncoder.queueInputBuffer(inIdx, 0, 0, audioPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            audioEncoder.stop();
            audioEncoder.release();

            if (!muxerStarted) return false;

            ByteBuffer vBuf = ByteBuffer.allocate(512 * 1024);
            MediaCodec.BufferInfo vInfo = new MediaCodec.BufferInfo();
            while (true) {
                int sampleSize = videoExtractor.readSampleData(vBuf, 0);
                if (sampleSize < 0) break;
                vInfo.offset = 0;
                vInfo.size = sampleSize;
                vInfo.presentationTimeUs = videoExtractor.getSampleTime();
                vInfo.flags = videoExtractor.getSampleFlags();
                muxer.writeSampleData(outVideoTrack, vBuf, vInfo);
                videoExtractor.advance();
            }

            videoExtractor.release();
            muxer.stop();
            muxer.release();
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    private static Bitmap createFallbackBg(int w, int h, int idx) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        int[][] cols = {{0xFF0F2027, 0xFF2C5364}, {0xFF1A2980, 0xFF26D0CE}, {0xFF42275A, 0xFF734B6D}};
        int[] pair = cols[idx % cols.length];
        Paint p = new Paint();
        p.setShader(new LinearGradient(0, 0, w, h, pair, pair, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        return b;
    }
}
