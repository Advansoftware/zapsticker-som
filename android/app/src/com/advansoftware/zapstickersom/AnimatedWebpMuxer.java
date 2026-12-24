package com.advansoftware.zapstickersom;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java RFC 9649 Extended Animated WebP muxer (zero native/FFmpeg dependencies).
 * Combines single-frame WebP blobs from Android Bitmap.compress(...) into a valid
 * looping animated WebP (RIFF + VP8X + ANIM + N x ANMF) compatible with WhatsApp.
 */
final class AnimatedWebpMuxer {

    private AnimatedWebpMuxer() {}

    static byte[] mux(List<byte[]> singleFrameWebps, int width, int height, int frameDurationMs) throws IOException {
        if (singleFrameWebps == null || singleFrameWebps.size() < 2) {
            throw new IllegalArgumentException("Animated WebP requires at least 2 frames.");
        }
        int safeW = Math.max(1, width);
        int safeH = Math.max(1, height);
        int safeDur = Math.max(16, Math.min(10000, frameDurationMs));

        boolean anyAlpha = false;
        List<byte[]> framePayloads = new ArrayList<>(singleFrameWebps.size());

        for (byte[] webp : singleFrameWebps) {
            ParsedFrame pf = extractFrameChunks(webp);
            if (pf.hasAlpha) anyAlpha = true;
            framePayloads.add(pf.chunks);
        }

        // Build VP8X (10 bytes payload), ANIM (6 bytes payload), and ANMF frames
        ByteArrayOutputStream riffBody = new ByteArrayOutputStream();
        riffBody.write("WEBP".getBytes(StandardCharsets.US_ASCII));

        // VP8X chunk: flags (byte 0: bit 1 = animation (0x02), bit 4 = alpha (0x10))
        byte[] vp8x = new byte[10];
        vp8x[0] = (byte) (0x02 | (anyAlpha ? 0x10 : 0x00));
        writeU24LE(vp8x, 4, safeW - 1);
        writeU24LE(vp8x, 7, safeH - 1);
        writeChunk(riffBody, "VP8X", vp8x);

        // ANIM chunk: 4-byte transparent BGRA background + 2-byte loop count (0 = infinite)
        byte[] anim = new byte[6];
        writeChunk(riffBody, "ANIM", anim);

        // ANMF chunks
        for (byte[] payload : framePayloads) {
            ByteArrayOutputStream anmf = new ByteArrayOutputStream(16 + payload.length);
            byte[] header = new byte[16];
            // frame X/2 (0), frame Y/2 (0)
            writeU24LE(header, 0, 0);
            writeU24LE(header, 3, 0);
            // frame width - 1, height - 1
            writeU24LE(header, 6, safeW - 1);
            writeU24LE(header, 9, safeH - 1);
            // frame duration ms
            writeU24LE(header, 12, safeDur);
            // flags: bit 1 = blending off (do not blend, 0x02), bit 0 = dispose to bg (0x01) -> 0x03
            header[15] = 0x03;
            anmf.write(header);
            anmf.write(payload);
            writeChunk(riffBody, "ANMF", anmf.toByteArray());
        }

        byte[] bodyBytes = riffBody.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream(8 + bodyBytes.length);
        out.write("RIFF".getBytes(StandardCharsets.US_ASCII));
        writeU32LE(out, bodyBytes.length);
        out.write(bodyBytes);
        return out.toByteArray();
    }

    private static final class ParsedFrame {
        final byte[] chunks;
        final boolean hasAlpha;

        ParsedFrame(byte[] chunks, boolean hasAlpha) {
            this.chunks = chunks;
            this.hasAlpha = hasAlpha;
        }
    }

    /**
     * Extracts ALPH + (VP8 | VP8L) chunks from a single-frame WebP container.
     * Drops container-level VP8X, ICCP, EXIF, XMP, and ANIM headers.
     */
    private static ParsedFrame extractFrameChunks(byte[] webp) throws IOException {
        if (webp == null || webp.length < 20
                || !startsWith(webp, 0, "RIFF")
                || !startsWith(webp, 8, "WEBP")) {
            throw new IllegalArgumentException("Invalid single-frame WebP input.");
        }

        ByteArrayOutputStream alphBuf = null;
        ByteArrayOutputStream imgBuf = null;
        boolean hasAlpha = false;

        int offset = 12;
        while (offset + 8 <= webp.length) {
            String fourcc = new String(webp, offset, 4, StandardCharsets.US_ASCII);
            int size = (webp[offset + 4] & 0xFF)
                    | ((webp[offset + 5] & 0xFF) << 8)
                    | ((webp[offset + 6] & 0xFF) << 16)
                    | ((webp[offset + 7] & 0xFF) << 24);
            if (size < 0 || offset + 8L + size > webp.length) {
                break;
            }
            int paddedSize = size + (size & 1);
            if ("ALPH".equals(fourcc)) {
                hasAlpha = true;
                alphBuf = new ByteArrayOutputStream(8 + paddedSize);
                alphBuf.write(webp, offset, 8 + size);
                if ((size & 1) == 1) alphBuf.write(0);
            } else if ("VP8 ".equals(fourcc) || "VP8L".equals(fourcc)) {
                if ("VP8L".equals(fourcc) && size >= 5) {
                    // Check VP8L alpha_is_used bit (bit 4 of byte 4 after 0x2F signature)
                    if ((webp[offset + 12] & 0x10) != 0) hasAlpha = true;
                }
                imgBuf = new ByteArrayOutputStream(8 + paddedSize);
                imgBuf.write(webp, offset, 8 + size);
                if ((size & 1) == 1) imgBuf.write(0);
            } else if ("VP8X".equals(fourcc) && size >= 1) {
                if ((webp[offset + 8] & 0x10) != 0) hasAlpha = true;
            }
            offset += 8 + paddedSize;
        }

        if (imgBuf == null) {
            throw new IllegalArgumentException("Single-frame WebP missing VP8/VP8L bitstream.");
        }

        ByteArrayOutputStream combined = new ByteArrayOutputStream(
                (alphBuf != null ? alphBuf.size() : 0) + imgBuf.size()
        );
        if (alphBuf != null) combined.write(alphBuf.toByteArray());
        combined.write(imgBuf.toByteArray());
        return new ParsedFrame(combined.toByteArray(), hasAlpha);
    }

    private static void writeChunk(ByteArrayOutputStream out, String fourcc, byte[] payload) throws IOException {
        out.write(fourcc.getBytes(StandardCharsets.US_ASCII));
        writeU32LE(out, payload.length);
        out.write(payload);
        if ((payload.length & 1) == 1) {
            out.write(0);
        }
    }

    private static void writeU24LE(byte[] buf, int offset, int val) {
        buf[offset] = (byte) (val & 0xFF);
        buf[offset + 1] = (byte) ((val >>> 8) & 0xFF);
        buf[offset + 2] = (byte) ((val >>> 16) & 0xFF);
    }

    private static void writeU32LE(ByteArrayOutputStream out, int val) {
        out.write(val & 0xFF);
        out.write((val >>> 8) & 0xFF);
        out.write((val >>> 16) & 0xFF);
        out.write((val >>> 24) & 0xFF);
    }

    private static boolean startsWith(byte[] bytes, int offset, String ascii) {
        if (bytes.length < offset + ascii.length()) return false;
        for (int i = 0; i < ascii.length(); i++) {
            if (bytes[offset + i] != (byte) ascii.charAt(i)) return false;
        }
        return true;
    }
}
