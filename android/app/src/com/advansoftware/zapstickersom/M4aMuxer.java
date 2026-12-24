package com.advansoftware.zapstickersom;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Pure-Java ISO-BMFF M4A (AAC-LC) muxer producing edit-list-free containers (ZERO `edts` boxes)
 * that satisfy Meta's official WhatsApp StickerPackValidator `isMp4` and `!mp4HasEditList` checks.
 */
final class M4aMuxer {
    private static final int SAMPLES_PER_AAC_FRAME = 1024;

    private M4aMuxer() {}

    static byte[] mux(List<byte[]> aacFrames, byte[] audioSpecificConfig, int sampleRate, int channelCount) throws IOException {
        if (aacFrames == null || aacFrames.isEmpty()) {
            throw new IllegalArgumentException("Cannot mux empty AAC frame list.");
        }
        if (audioSpecificConfig == null || audioSpecificConfig.length < 2) {
            audioSpecificConfig = new byte[]{0x12, 0x08}; // AAC-LC, 44100 Hz, mono
        }

        int frameCount = aacFrames.size();
        long totalSamples = (long) frameCount * SAMPLES_PER_AAC_FRAME;

        // Calculate mdat payload size
        int mdatPayloadSize = 0;
        for (byte[] f : aacFrames) {
            mdatPayloadSize += f.length;
        }

        // Fixed header boxes
        byte[] ftyp = buildFtyp();
        int mdatTotalSize = 8 + mdatPayloadSize;
        int chunkOffset = ftyp.length + 8; // bytes before raw AAC data in mdat

        // Build moov containing ONLY mvhd + trak(tkhd, mdia(mdhd, hdlr, minf(smhd, dinf, stbl))) -> ZERO edts!
        byte[] esds = buildEsds(audioSpecificConfig, sampleRate, totalSamples, mdatPayloadSize);
        byte[] mp4a = buildMp4a(channelCount, sampleRate, esds);
        byte[] stsd = buildStsd(mp4a);
        byte[] stts = buildStts(frameCount, SAMPLES_PER_AAC_FRAME);
        byte[] stsc = buildStsc(frameCount);
        byte[] stsz = buildStsz(aacFrames);
        byte[] stco = buildStco(chunkOffset);
        byte[] stbl = box("stbl", concat(stsd, stts, stsc, stsz, stco));

        byte[] smhd = buildSmhd();
        byte[] dinf = buildDinf();
        byte[] minf = box("minf", concat(smhd, dinf, stbl));

        byte[] mdhd = buildMdhd(sampleRate, totalSamples);
        byte[] hdlr = buildHdlr();
        byte[] mdia = box("mdia", concat(mdhd, hdlr, minf));

        long movieDurationMs = Math.max(1L, (totalSamples * 1000L) / sampleRate);
        byte[] tkhd = buildTkhd(movieDurationMs);
        byte[] trak = box("trak", concat(tkhd, mdia));

        byte[] mvhd = buildMvhd(movieDurationMs);
        byte[] moov = box("moov", concat(mvhd, trak));

        // Assemble final file: ftyp + mdat + moov
        ByteArrayOutputStream out = new ByteArrayOutputStream(ftyp.length + mdatTotalSize + moov.length);
        out.write(ftyp);
        out.write(u32BE(mdatTotalSize));
        out.write("mdat".getBytes(StandardCharsets.US_ASCII));
        for (byte[] f : aacFrames) {
            out.write(f);
        }
        out.write(moov);
        return out.toByteArray();
    }

    private static byte[] buildFtyp() throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write("M4A ".getBytes(StandardCharsets.US_ASCII));
        p.write(u32BE(0));
        p.write("M4A ".getBytes(StandardCharsets.US_ASCII));
        p.write("mp42".getBytes(StandardCharsets.US_ASCII));
        p.write("isom".getBytes(StandardCharsets.US_ASCII));
        return box("ftyp", p.toByteArray());
    }

    private static byte[] buildMvhd(long durationMs) throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream(100);
        p.write(u32BE(0));          // version 0 + flags
        p.write(u32BE(0));          // creation time
        p.write(u32BE(0));          // modification time
        p.write(u32BE(1000));       // timescale = 1000 (ms)
        p.write(u32BE((int) durationMs));
        p.write(u32BE(0x00010000)); // rate = 1.0
        p.write(u16BE(0x0100));     // volume = 1.0
        p.write(new byte[10]);      // reserved
        p.write(unityMatrix());
        p.write(new byte[24]);      // pre_defined
        p.write(u32BE(2));          // next_track_ID
        return box("mvhd", p.toByteArray());
    }

    private static byte[] buildTkhd(long durationMs) throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream(84);
        p.write(u32BE(0x00000007)); // version 0, enabled | in_movie | in_preview
        p.write(u32BE(0));          // creation time
        p.write(u32BE(0));          // modification time
        p.write(u32BE(1));          // track ID
        p.write(u32BE(0));          // reserved
        p.write(u32BE((int) durationMs));
        p.write(new byte[8]);       // reserved
        p.write(u16BE(0));          // layer
        p.write(u16BE(0));          // alternate group
        p.write(u16BE(0x0100));     // volume = 1.0 (audio)
        p.write(u16BE(0));          // reserved
        p.write(unityMatrix());
        p.write(u32BE(0));          // width
        p.write(u32BE(0));          // height
        return box("tkhd", p.toByteArray());
    }

    private static byte[] buildMdhd(int sampleRate, long totalSamples) throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream(24);
        p.write(u32BE(0));          // version 0 + flags
        p.write(u32BE(0));          // creation time
        p.write(u32BE(0));          // modification time
        p.write(u32BE(sampleRate)); // timescale = sampleRate
        p.write(u32BE((int) totalSamples));
        p.write(u16BE(0x55C4));     // language "und"
        p.write(u16BE(0));          // pre_defined
        return box("mdhd", p.toByteArray());
    }

    private static byte[] buildHdlr() throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream(36);
        p.write(u32BE(0));          // version 0 + flags
        p.write(u32BE(0));          // pre_defined
        p.write("soun".getBytes(StandardCharsets.US_ASCII));
        p.write(new byte[12]);      // reserved
        p.write("SoundHandler\0".getBytes(StandardCharsets.US_ASCII));
        return box("hdlr", p.toByteArray());
    }

    private static byte[] buildSmhd() throws IOException {
        return box("smhd", new byte[8]);
    }

    private static byte[] buildDinf() throws IOException {
        byte[] url = box("url ", u32BE(0x00000001)); // self-contained
        ByteArrayOutputStream dref = new ByteArrayOutputStream();
        dref.write(u32BE(0)); // version 0 + flags
        dref.write(u32BE(1)); // entry count
        dref.write(url);
        return box("dinf", box("dref", dref.toByteArray()));
    }

    private static byte[] buildStsd(byte[] mp4a) throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(u32BE(0)); // version 0 + flags
        p.write(u32BE(1)); // entry count
        p.write(mp4a);
        return box("stsd", p.toByteArray());
    }

    private static byte[] buildMp4a(int channelCount, int sampleRate, byte[] esds) throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(new byte[6]);              // reserved
        p.write(u16BE(1));                 // data_reference_index
        p.write(new byte[8]);              // reserved
        p.write(u16BE(channelCount));      // channelcount
        p.write(u16BE(16));                // samplesize
        p.write(u16BE(0));                 // pre_defined
        p.write(u16BE(0));                 // reserved
        p.write(u32BE(sampleRate << 16));  // 16.16 fixed-point sample rate
        p.write(esds);
        return box("mp4a", p.toByteArray());
    }

    private static byte[] buildEsds(byte[] asc, int sampleRate, long totalSamples, int totalBytes) throws IOException {
        long avgBitrate = totalSamples > 0 ? ((long) totalBytes * 8L * sampleRate) / totalSamples : 48000L;

        // DecoderSpecificInfo (tag 0x05)
        ByteArrayOutputStream dsi = descriptor(0x05, asc);

        // DecoderConfigDescriptor (tag 0x04)
        ByteArrayOutputStream dcdBody = new ByteArrayOutputStream();
        dcdBody.write(0x40);                 // objectTypeIndication: MPEG-4 Audio
        dcdBody.write(0x15);                 // streamType: audio (5<<2 | 1)
        dcdBody.write(new byte[]{0, 0, 0});  // bufferSizeDB
        dcdBody.write(u32BE((int) Math.max(avgBitrate, 48000L))); // maxBitrate
        dcdBody.write(u32BE((int) avgBitrate));                   // avgBitrate
        dcdBody.write(dsi.toByteArray());
        ByteArrayOutputStream dcd = descriptor(0x04, dcdBody.toByteArray());

        // SLConfigDescriptor (tag 0x06)
        ByteArrayOutputStream sl = descriptor(0x06, new byte[]{0x02});

        // ES_Descriptor (tag 0x03)
        ByteArrayOutputStream esBody = new ByteArrayOutputStream();
        esBody.write(u16BE(1)); // ES_ID
        esBody.write(0x00);     // flags
        esBody.write(dcd.toByteArray());
        esBody.write(sl.toByteArray());
        ByteArrayOutputStream es = descriptor(0x03, esBody.toByteArray());

        ByteArrayOutputStream full = new ByteArrayOutputStream();
        full.write(u32BE(0)); // version 0 + flags
        full.write(es.toByteArray());
        return box("esds", full.toByteArray());
    }

    private static ByteArrayOutputStream descriptor(int tag, byte[] payload) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(2 + payload.length);
        out.write(tag);
        out.write(payload.length & 0x7F);
        out.write(payload);
        return out;
    }

    private static byte[] buildStts(int frameCount, int samplesPerFrame) throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream(16);
        p.write(u32BE(0));
        p.write(u32BE(1));
        p.write(u32BE(frameCount));
        p.write(u32BE(samplesPerFrame));
        return box("stts", p.toByteArray());
    }

    private static byte[] buildStsc(int frameCount) throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream(20);
        p.write(u32BE(0));
        p.write(u32BE(1));
        p.write(u32BE(1));          // first_chunk
        p.write(u32BE(frameCount)); // all frames in single chunk
        p.write(u32BE(1));          // sample_description_index
        return box("stsc", p.toByteArray());
    }

    private static byte[] buildStsz(List<byte[]> frames) throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream(12 + frames.size() * 4);
        p.write(u32BE(0));
        p.write(u32BE(0)); // variable sizes
        p.write(u32BE(frames.size()));
        for (byte[] f : frames) {
            p.write(u32BE(f.length));
        }
        return box("stsz", p.toByteArray());
    }

    private static byte[] buildStco(int chunkOffset) throws IOException {
        ByteArrayOutputStream p = new ByteArrayOutputStream(12);
        p.write(u32BE(0));
        p.write(u32BE(1));
        p.write(u32BE(chunkOffset));
        return box("stco", p.toByteArray());
    }

    private static byte[] box(String type, byte[] payload) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8 + payload.length);
        out.write(u32BE(8 + payload.length));
        out.write(type.getBytes(StandardCharsets.US_ASCII));
        out.write(payload);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part);
        return out.toByteArray();
    }

    private static byte[] unityMatrix() {
        return new byte[]{
                0, 1, 0, 0,  0, 0, 0, 0,  0, 0, 0, 0,
                0, 0, 0, 0,  0, 1, 0, 0,  0, 0, 0, 0,
                0, 0, 0, 0,  0, 0, 0, 0,  0x40, 0, 0, 0
        };
    }

    private static byte[] u32BE(int v) {
        return new byte[]{
                (byte) ((v >>> 24) & 0xFF),
                (byte) ((v >>> 16) & 0xFF),
                (byte) ((v >>> 8) & 0xFF),
                (byte) (v & 0xFF)
        };
    }

    private static byte[] u16BE(int v) {
        return new byte[]{
                (byte) ((v >>> 8) & 0xFF),
                (byte) (v & 0xFF)
        };
    }
}
