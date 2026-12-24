package com.advansoftware.zapstickersom;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * 100% on-device audio processor using Android MediaExtractor + MediaCodec + pure-Java DSP.
 * Outputs edit-list-free AAC-LC .m4a (<= 256 KB, <= 10s) verified for Meta WhatsApp Sound Stickers.
 */
final class LocalAudioProcessor {
    private static final int OUT_SAMPLE_RATE = 44100;
    private static final int OUT_CHANNELS = 1;
    private static final int SAMPLES_PER_FRAME = 1024;
    private static final int MAX_DURATION_MS = 9800;

    static final class AudioResult {
        final File file;
        final long durationMs;
        final int bytes;

        AudioResult(File file, long durationMs, int bytes) {
            this.file = file;
            this.durationMs = durationMs;
            this.bytes = bytes;
        }
    }

    interface ProgressListener {
        void onProgress(float ratio, String label);
    }

    private LocalAudioProcessor() {}

    static AudioResult processToM4a(
            File sourceFile,
            File outFile,
            double startSec,
            double clipDurationSec,
            double speed,
            String voiceEffect,
            ProgressListener listener
    ) throws Exception {
        if (sourceFile == null || !sourceFile.exists()) return null;

        if (listener != null) listener.onProgress(0.05f, "Etapa 2/4 · Lendo faixa de áudio...");

        DecodedPcm decoded = decodeAudioToMono(sourceFile, startSec, clipDurationSec);
        if (decoded == null || decoded.samples.length < 400) {
            return null;
        }

        if (listener != null) listener.onProgress(0.40f, "Etapa 2/4 · Aplicando efeito e sincronizando...");

        // Resample to 44100 Hz applying playback speed
        double safeSpeed = Math.max(0.75, Math.min(2.0, speed));
        double targetSec = Math.min(9.5, Math.max(0.3, (decoded.samples.length / (double) decoded.sampleRate) / safeSpeed));
        int targetLen = (int) Math.round(targetSec * OUT_SAMPLE_RATE);
        targetLen = Math.min(targetLen, (int) (MAX_DURATION_MS * OUT_SAMPLE_RATE / 1000L));
        float[] pcm = resampleLinear(decoded.samples, decoded.sampleRate, OUT_SAMPLE_RATE, safeSpeed, targetLen);

        // Apply voice effects
        if ("chipmunk".equals(voiceEffect)) {
            pcm = pitchShiftOla(pcm, 1.35f);
            applyNormalizeAndDcBlock(pcm, 0.88f);
        } else if ("deep".equals(voiceEffect)) {
            pcm = pitchShiftOla(pcm, 0.74f);
            applyNormalizeAndDcBlock(pcm, 0.88f);
        } else if ("bassmeme".equals(voiceEffect)) {
            applyBassMeme(pcm);
        } else {
            applyNormalizeAndDcBlock(pcm, 0.88f);
        }

        // Smooth 60ms fade-in and fade-out
        int fadeSamples = Math.min((int) (OUT_SAMPLE_RATE * 0.06), pcm.length / 4);
        for (int i = 0; i < fadeSamples; i++) {
            float g = i / (float) Math.max(1, fadeSamples);
            pcm[i] *= g;
            pcm[pcm.length - 1 - i] *= g;
        }

        // Pad to multiple of 1024 samples for clean AAC frames
        int paddedLen = ((pcm.length + SAMPLES_PER_FRAME - 1) / SAMPLES_PER_FRAME) * SAMPLES_PER_FRAME;
        short[] pcm16 = new short[paddedLen];
        for (int i = 0; i < pcm.length; i++) {
            int s = Math.round(Math.max(-1f, Math.min(1f, pcm[i])) * 32767f);
            pcm16[i] = (short) s;
        }

        if (listener != null) listener.onProgress(0.68f, "Etapa 2/4 · Codificando som oficial M4A...");

        // Adaptive bitrate so output always stays <= 250 KB
        int[] bitrates = new int[]{64000, 48000, 32000};
        byte[] finalM4a = null;
        long finalDurMs = Math.max(100L, Math.round((paddedLen * 1000.0) / OUT_SAMPLE_RATE));

        for (int bitrate : bitrates) {
            EncodedAac encoded = encodeAac(pcm16, OUT_SAMPLE_RATE, OUT_CHANNELS, bitrate);
            byte[] candidate = M4aMuxer.mux(encoded.frames, encoded.asc, OUT_SAMPLE_RATE, OUT_CHANNELS);
            finalM4a = candidate;
            finalDurMs = Math.max(100L, ((long) encoded.frames.size() * SAMPLES_PER_FRAME * 1000L) / OUT_SAMPLE_RATE);
            if (candidate.length <= 250 * 1024) {
                break;
            }
        }

        if (finalM4a == null || finalM4a.length == 0) return null;
        if (finalDurMs > 10000L) {
            throw new IOException("Duração do áudio excedeu 10 segundos.");
        }
        StickerStore.validateM4a(finalM4a, finalDurMs);

        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(finalM4a);
            fos.getFD().sync();
        }

        if (listener != null) listener.onProgress(1.0f, "Etapa 2/4 · Som pronto!");
        return new AudioResult(outFile, finalDurMs, finalM4a.length);
    }

    private static final class DecodedPcm {
        final float[] samples;
        final int sampleRate;

        DecodedPcm(float[] samples, int sampleRate) {
            this.samples = samples;
            this.sampleRate = sampleRate;
        }
    }

    private static final class EncodedAac {
        final List<byte[]> frames;
        final byte[] asc;

        EncodedAac(List<byte[]> frames, byte[] asc) {
            this.frames = frames;
            this.asc = asc;
        }
    }

    private static DecodedPcm decodeAudioToMono(File sourceFile, double startSec, double clipDurationSec) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        try {
            extractor.setDataSource(sourceFile.getAbsolutePath());
            int audioTrack = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i;
                    format = f;
                    break;
                }
            }
            if (audioTrack < 0 || format == null) {
                return null;
            }

            extractor.selectTrack(audioTrack);
            long startUs = Math.max(0L, Math.round(startSec * 1_000_000.0));
            long endUs = startUs + Math.max(250_000L, Math.round(clipDurationSec * 1_000_000.0));
            if (startUs > 0) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            }

            String mime = format.getString(MediaFormat.KEY_MIME);
            int sampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : OUT_SAMPLE_RATE;
            int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;

            decoder = MediaCodec.createDecoderByType(mime);
            decoder.configure(format, null, null, 0);
            decoder.start();

            int maxSamples = (int) (Math.min(15.0, clipDurationSec + 0.5) * sampleRate);
            FloatList out = new FloatList(Math.min(maxSamples, sampleRate * 6));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int emptyPollCount = 0;

            while (!outputDone && out.size() < maxSamples) {
                if (!inputDone) {
                    int inIdx = decoder.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = decoder.getInputBuffer(inIdx);
                        if (inBuf != null) {
                            int read = extractor.readSampleData(inBuf, 0);
                            long ptsUs = extractor.getSampleTime();
                            if (read < 0 || (ptsUs >= 0 && ptsUs > endUs + 250_000L)) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                decoder.queueInputBuffer(inIdx, 0, read, Math.max(0L, ptsUs), 0);
                                extractor.advance();
                            }
                        }
                    }
                }

                int outIdx = decoder.dequeueOutputBuffer(info, 10000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFmt = decoder.getOutputFormat();
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                    emptyPollCount = 0;
                } else if (outIdx >= 0) {
                    emptyPollCount = 0;
                    ByteBuffer outBuf = decoder.getOutputBuffer(outIdx);
                    if (outBuf != null && info.size > 0) {
                        long bufStartUs = info.presentationTimeUs;
                        int numShorts = info.size / 2;
                        int numFrames = Math.max(0, numShorts / Math.max(1, channels));
                        long bufEndUs = bufStartUs + (numFrames * 1_000_000L) / Math.max(1, sampleRate);

                        if (bufEndUs >= startUs && bufStartUs <= endUs) {
                            outBuf.position(info.offset);
                            outBuf.limit(info.offset + info.size);
                            outBuf.order(ByteOrder.LITTLE_ENDIAN);
                            for (int f = 0; f < numFrames; f++) {
                                long frameUs = bufStartUs + (f * 1_000_000L) / Math.max(1, sampleRate);
                                float mono = 0f;
                                for (int c = 0; c < channels; c++) {
                                    if (outBuf.remaining() >= 2) {
                                        mono += outBuf.getShort() / 32768f;
                                    }
                                }
                                if (frameUs >= startUs && frameUs <= endUs && out.size() < maxSamples) {
                                    out.add(mono / Math.max(1, channels));
                                }
                            }
                        }
                    }
                    decoder.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 || info.presentationTimeUs > endUs + 250_000L) {
                        outputDone = true;
                    }
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (inputDone && ++emptyPollCount > 40) {
                        outputDone = true;
                    }
                }
            }

            if (out.size() == 0) return null;
            return new DecodedPcm(out.toArray(), sampleRate);
        } finally {
            if (decoder != null) {
                try { decoder.stop(); } catch (Exception ignored) {}
                try { decoder.release(); } catch (Exception ignored) {}
            }
            try { extractor.release(); } catch (Exception ignored) {}
        }
    }

    private static EncodedAac encodeAac(short[] pcm16, int sampleRate, int channels, int bitrate) throws IOException {
        MediaCodec encoder = null;
        try {
            MediaFormat fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
            fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();

            List<byte[]> frames = new ArrayList<>();
            byte[] asc = null;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int sampleOffset = 0;
            boolean inputDone = false;
            boolean outputDone = false;
            int emptyPolls = 0;

            while (!outputDone) {
                if (!inputDone) {
                    int inIdx = encoder.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = encoder.getInputBuffer(inIdx);
                        if (inBuf != null) {
                            inBuf.clear();
                            if (sampleOffset >= pcm16.length) {
                                encoder.queueInputBuffer(inIdx, 0, 0, (sampleOffset * 1_000_000L) / sampleRate,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                int maxShorts = inBuf.remaining() / 2;
                                int toWrite = Math.min(Math.min(maxShorts, SAMPLES_PER_FRAME), pcm16.length - sampleOffset);
                                inBuf.order(ByteOrder.LITTLE_ENDIAN);
                                for (int i = 0; i < toWrite; i++) {
                                    inBuf.putShort(pcm16[sampleOffset + i]);
                                }
                                long ptsUs = (sampleOffset * 1_000_000L) / sampleRate;
                                encoder.queueInputBuffer(inIdx, 0, toWrite * 2, ptsUs, 0);
                                sampleOffset += toWrite;
                            }
                        }
                    }
                }

                // Always drain all pending output buffers
                while (true) {
                    int outIdx = encoder.dequeueOutputBuffer(info, inputDone ? 10000 : 0);
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat outFmt = encoder.getOutputFormat();
                        ByteBuffer csd0 = outFmt.getByteBuffer("csd-0");
                        if (csd0 != null && csd0.remaining() >= 2) {
                            asc = new byte[csd0.remaining()];
                            csd0.duplicate().get(asc);
                        }
                        emptyPolls = 0;
                    } else if (outIdx >= 0) {
                        emptyPolls = 0;
                        ByteBuffer outBuf = encoder.getOutputBuffer(outIdx);
                        if (outBuf != null && info.size > 0) {
                            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                if (asc == null && info.size >= 2) {
                                    asc = new byte[info.size];
                                    outBuf.position(info.offset);
                                    outBuf.get(asc, 0, info.size);
                                }
                            } else {
                                byte[] frame = new byte[info.size];
                                outBuf.position(info.offset);
                                outBuf.get(frame, 0, info.size);
                                frames.add(frame);
                            }
                        }
                        encoder.releaseOutputBuffer(outIdx, false);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true;
                            break;
                        }
                    } else {
                        if (inputDone && ++emptyPolls > 50) {
                            outputDone = true;
                        }
                        break;
                    }
                }
            }

            if (asc == null || asc.length < 2) {
                asc = new byte[]{0x12, 0x08}; // AAC-LC, 44100 Hz, mono fallback
            }
            return new EncodedAac(frames, asc);
        } finally {
            if (encoder != null) {
                try { encoder.stop(); } catch (Exception ignored) {}
                try { encoder.release(); } catch (Exception ignored) {}
            }
        }
    }

    private static float[] resampleLinear(float[] in, int inRate, int outRate, double speed, int targetLen) {
        float[] out = new float[targetLen];
        double ratio = (inRate / (double) outRate) * speed;
        for (int i = 0; i < targetLen; i++) {
            double srcPos = i * ratio;
            int idx = (int) srcPos;
            if (idx >= in.length - 1) {
                out[i] = in[in.length - 1];
            } else {
                float frac = (float) (srcPos - idx);
                out[i] = in[idx] * (1f - frac) + in[idx + 1] * frac;
            }
        }
        return out;
    }

    /**
     * Simple duration-preserving Hann-window Overlap-Add (OLA) pitch shifter.
     */
    private static float[] pitchShiftOla(float[] in, float pitchFactor) {
        if (in.length < 2048 || Math.abs(pitchFactor - 1f) < 0.02f) return in;
        int winSize = 1024;
        int outHop = 256;
        int inHop = Math.max(64, Math.round(outHop / pitchFactor));
        int stretchedLen = Math.max(winSize + 1, Math.round(in.length * pitchFactor));
        float[] stretched = new float[stretchedLen];
        float[] norm = new float[stretchedLen];
        float[] hann = new float[winSize];
        for (int i = 0; i < winSize; i++) {
            hann[i] = (float) (0.5 * (1.0 - Math.cos((2.0 * Math.PI * i) / (winSize - 1))));
        }

        int outPos = 0;
        int inPos = 0;
        while (inPos + winSize < in.length && outPos + winSize < stretchedLen) {
            for (int i = 0; i < winSize; i++) {
                float w = hann[i];
                stretched[outPos + i] += in[inPos + i] * w;
                norm[outPos + i] += w;
            }
            inPos += inHop;
            outPos += outHop;
        }
        for (int i = 0; i < stretchedLen; i++) {
            if (norm[i] > 0.001f) stretched[i] /= norm[i];
        }

        // Resample stretched buffer back to original length -> shifts pitch while keeping duration!
        float[] resampled = new float[in.length];
        float step = (stretchedLen - 1) / (float) Math.max(1, in.length - 1);
        for (int i = 0; i < in.length; i++) {
            float pos = i * step;
            int idx = Math.min(stretchedLen - 2, (int) pos);
            float f = pos - idx;
            resampled[i] = stretched[idx] * (1f - f) + stretched[idx + 1] * f;
        }
        return resampled;
    }

    private static void applyNormalizeAndDcBlock(float[] pcm, float targetPeak) {
        float prevX = 0f, prevY = 0f;
        float peak = 0.001f;
        for (int i = 0; i < pcm.length; i++) {
            float x = pcm[i];
            float y = x - prevX + 0.995f * prevY;
            prevX = x;
            prevY = y;
            pcm[i] = y;
            float a = Math.abs(y);
            if (a > peak) peak = a;
        }
        float gain = Math.min(3.5f, targetPeak / peak);
        for (int i = 0; i < pcm.length; i++) {
            pcm[i] = Math.max(-0.98f, Math.min(0.98f, pcm[i] * gain));
        }
    }

    private static void applyBassMeme(float[] pcm) {
        float lp = 0f;
        float alpha = 0.055f; // ~400 Hz 1-pole low-pass boost
        for (int i = 0; i < pcm.length; i++) {
            lp += alpha * (pcm[i] - lp);
            float boosted = (pcm[i] * 1.4f + lp * 3.8f);
            pcm[i] = (float) Math.tanh(boosted) * 0.94f;
        }
    }

    private static final class FloatList {
        private float[] data;
        private int count = 0;

        FloatList(int initialCap) {
            data = new float[Math.max(1024, initialCap)];
        }

        void add(float v) {
            if (count == data.length) {
                float[] next = new float[data.length * 2];
                System.arraycopy(data, 0, next, 0, data.length);
                data = next;
            }
            data[count++] = v;
        }

        int size() { return count; }

        float[] toArray() {
            float[] res = new float[count];
            System.arraycopy(data, 0, res, 0, count);
            return res;
        }
    }
}
