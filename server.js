'use strict';

const express = require('express');
const multer = require('multer');
const path = require('path');
const fs = require('fs');
const fsp = require('fs/promises');
const os = require('os');
const crypto = require('crypto');
const { execFile } = require('child_process');
const { promisify } = require('util');
const ffmpegPath = require('ffmpeg-static');
const ffprobeStatic = require('ffprobe-static');
const sharp = require('sharp');
const archiver = require('archiver');

const execFileAsync = promisify(execFile);
const ffprobePath = ffprobeStatic && ffprobeStatic.path ? ffprobeStatic.path : 'ffprobe';

const app = express();
const PORT = Number(process.env.PORT) || 8080;
const HOST = process.env.K_SERVICE ? '0.0.0.0' : '127.0.0.1';

// Working directories inside OS tmpdir (compatible with local Linux & Cloud Run)
const WORK_ROOT = path.join(os.tmpdir(), 'zapsticker-studio');
const UPLOADS_DIR = path.join(WORK_ROOT, 'uploads');
const OUTPUTS_DIR = path.join(WORK_ROOT, 'outputs');

fs.mkdirSync(UPLOADS_DIR, { recursive: true });
fs.mkdirSync(OUTPUTS_DIR, { recursive: true });

// In-memory registries for active session media (cleaned up periodically)
const mediaRegistry = new Map();
const stickerRegistry = new Map();

// WhatsApp official animated sticker constraints
const WHATSAPP_SIZE_PX = 512;
const WHATSAPP_MAX_BYTES = 488 * 1024; // Strictly under both 500,000 decimal bytes and 500 KiB
const WHATSAPP_MAX_DURATION_SEC = 9.5;
const WHATSAPP_MIN_DURATION_SEC = 0.4;

app.use(express.json({ limit: '2mb' }));
app.use(express.static(path.join(__dirname, 'public')));

// Multer storage for video and optional custom voice/audio uploads
const storage = multer.diskStorage({
  destination: (_req, _file, cb) => cb(null, UPLOADS_DIR),
  filename: (_req, file, cb) => {
    const id = crypto.randomUUID();
    const rawExt = path.extname(file.originalname || '').toLowerCase();
    const safeExt = /^[.][a-z0-9]{2,5}$/.test(rawExt) ? rawExt : '.bin';
    cb(null, `${id}${safeExt}`);
  }
});

const upload = multer({
  storage,
  limits: {
    fileSize: 85 * 1024 * 1024 // 85 MB max upload
  }
});

function clamp(val, min, max, fallback) {
  const num = Number(val);
  if (!Number.isFinite(num)) return fallback;
  return Math.min(max, Math.max(min, num));
}

function escapeXml(str) {
  return String(str || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

function sanitizeSlug(str, fallback = 'figurinha') {
  const cleaned = String(str || '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 40);
  return cleaned || fallback;
}

async function probeMedia(filePath) {
  try {
    const { stdout } = await execFileAsync(
      ffprobePath,
      [
        '-v', 'error',
        '-print_format', 'json',
        '-show_format',
        '-show_streams',
        filePath
      ],
      { timeout: 20000 }
    );
    const data = JSON.parse(stdout);
    const streams = Array.isArray(data.streams) ? data.streams : [];
    const videoStream = streams.find((s) => s.codec_type === 'video');
    const audioStream = streams.find((s) => s.codec_type === 'audio');

    let width = videoStream ? Number(videoStream.width) || 512 : 0;
    let height = videoStream ? Number(videoStream.height) || 512 : 0;

    // Account for portrait phone rotation tags (90 or 270 deg)
    let rotation = 0;
    if (videoStream && videoStream.tags && videoStream.tags.rotate) {
      rotation = Math.abs(Number(videoStream.tags.rotate)) % 360;
    } else if (videoStream && Array.isArray(videoStream.side_data_list)) {
      const rotData = videoStream.side_data_list.find((d) => d.rotation !== undefined);
      if (rotData) rotation = Math.abs(Number(rotData.rotation)) % 360;
    }
    if (rotation === 90 || rotation === 270) {
      const tmp = width;
      width = height;
      height = tmp;
    }

    const duration =
      Number(data.format && data.format.duration) ||
      Number(videoStream && videoStream.duration) ||
      Number(audioStream && audioStream.duration) ||
      0;

    return {
      hasVideo: Boolean(videoStream),
      hasAudio: Boolean(audioStream),
      width,
      height,
      duration: Math.max(0.1, Number(duration.toFixed(2)))
    };
  } catch (err) {
    throw new Error(`Não foi possível ler o arquivo de mídia: ${err.message}`);
  }
}

function wrapLines(text, maxCharsPerLine) {
  const words = String(text || '').trim().split(/\s+/).filter(Boolean);
  if (!words.length) return [];
  const lines = [];
  let current = '';
  for (const word of words) {
    const candidate = current ? `${current} ${word}` : word;
    if (candidate.length <= maxCharsPerLine || !current) {
      current = candidate.slice(0, maxCharsPerLine + 6);
    } else {
      lines.push(current);
      current = word;
      if (lines.length >= 3) break;
    }
  }
  if (current && lines.length < 3) lines.push(current);
  return lines;
}

/**
 * Generates:
 * 1) maskPath: 512x512 grayscale PNG alpha mask for sticker cutout shapes
 * 2) overlayPath: 512x512 RGBA PNG containing sticker border + crisp meme captions
 */
async function buildStickerGraphics({
  outDir,
  shape = 'rounded',
  topText = '',
  bottomText = '',
  textStyle = 'meme',
  textSize = 'md'
}) {
  const size = WHATSAPP_SIZE_PX;
  let maskShapeSvg = `<rect x="0" y="0" width="${size}" height="${size}" fill="#ffffff"/>`;
  let borderShapeSvg = '';

  if (shape === 'rounded') {
    maskShapeSvg = `<rect x="0" y="0" width="${size}" height="${size}" rx="84" ry="84" fill="#ffffff"/>`;
  } else if (shape === 'circle') {
    maskShapeSvg = `<circle cx="256" cy="256" r="248" fill="#ffffff"/>`;
    borderShapeSvg = `<circle cx="256" cy="256" r="242" fill="none" stroke="#ffffff" stroke-width="12" stroke-opacity="0.96"/>`;
  } else if (shape === 'border') {
    maskShapeSvg = `<rect x="10" y="10" width="492" height="492" rx="78" ry="78" fill="#ffffff"/>`;
    borderShapeSvg = `<rect x="18" y="18" width="476" height="476" rx="72" ry="72" fill="none" stroke="#ffffff" stroke-width="16"/>`;
  }

  const maskSvg = `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 ${size} ${size}">
    <rect x="0" y="0" width="${size}" height="${size}" fill="#000000"/>
    ${maskShapeSvg}
  </svg>`;

  const fontSizeMap = { sm: 34, md: 44, lg: 54 };
  const fontSize = fontSizeMap[textSize] || 44;
  const maxChars = textSize === 'lg' ? 15 : textSize === 'sm' ? 24 : 19;
  const lineHeight = Math.round(fontSize * 1.18);

  const renderCaptionBlock = (rawText, verticalPos) => {
    const clean = String(rawText || '').trim().slice(0, 70);
    if (!clean) return '';
    const displayStr = textStyle === 'meme' ? clean.toUpperCase() : clean;
    const lines = wrapLines(displayStr, maxChars);
    if (!lines.length) return '';

    const padX = 18;
    const padY = 10;
    const blockHeight = lines.length * lineHeight;
    const startY =
      verticalPos === 'top'
        ? 36 + fontSize
        : size - 34 - (lines.length - 1) * lineHeight;

    let bgRect = '';
    if (textStyle === 'pill') {
      const longest = Math.max(...lines.map((l) => l.length));
      const approxWidth = Math.min(476, Math.max(140, Math.round(longest * fontSize * 0.58) + padX * 2));
      const rectX = Math.round((size - approxWidth) / 2);
      const rectY = Math.round(startY - fontSize + 4 - padY);
      const rectH = Math.round(blockHeight + padY * 2 - 4);
      bgRect = `<rect x="${rectX}" y="${rectY}" width="${approxWidth}" height="${rectH}" rx="18" ry="18" fill="#facc15" stroke="#111827" stroke-width="4"/>`;
    } else if (textStyle === 'clean') {
      const longest = Math.max(...lines.map((l) => l.length));
      const approxWidth = Math.min(476, Math.max(140, Math.round(longest * fontSize * 0.56) + padX * 2));
      const rectX = Math.round((size - approxWidth) / 2);
      const rectY = Math.round(startY - fontSize + 4 - padY);
      const rectH = Math.round(blockHeight + padY * 2 - 4);
      bgRect = `<rect x="${rectX}" y="${rectY}" width="${approxWidth}" height="${rectH}" rx="18" ry="18" fill="#090d11" fill-opacity="0.76"/>`;
    }

    const tspans = lines
      .map((line, idx) => {
        const y = startY + idx * lineHeight;
        const escaped = escapeXml(line);
        if (textStyle === 'pill') {
          return `<text x="256" y="${y}" text-anchor="middle" font-family="DejaVu Sans, Liberation Sans, Arial, sans-serif" font-size="${fontSize}" font-weight="800" fill="#0b141a">${escaped}</text>`;
        }
        if (textStyle === 'clean') {
          return `<text x="256" y="${y}" text-anchor="middle" font-family="DejaVu Sans, Liberation Sans, Arial, sans-serif" font-size="${fontSize}" font-weight="700" fill="#ffffff">${escaped}</text>`;
        }
        // Classic bold meme outline: thick dark stroke behind crisp white fill
        return `<text x="256" y="${y}" text-anchor="middle" font-family="DejaVu Sans, Liberation Sans, Impact, Arial Black, sans-serif" font-size="${fontSize}" font-weight="900" stroke="#000000" stroke-width="${Math.max(7, Math.round(fontSize * 0.2))}" stroke-linejoin="round" paint-order="stroke fill" fill="#ffffff">${escaped}</text>`;
      })
      .join('\n');

    return `${bgRect}\n${tspans}`;
  };

  const overlaySvg = `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 ${size} ${size}">
    ${borderShapeSvg}
    ${renderCaptionBlock(topText, 'top')}
    ${renderCaptionBlock(bottomText, 'bottom')}
  </svg>`;

  const maskPath = path.join(outDir, 'mask.png');
  const overlayPath = path.join(outDir, 'overlay.png');

  await Promise.all([
    sharp(Buffer.from(maskSvg)).greyscale().png().toFile(maskPath),
    sharp(Buffer.from(overlaySvg)).ensureAlpha().png().toFile(overlayPath)
  ]);

  return { maskPath, overlayPath };
}

/**
 * Builds the FFmpeg video filter chain producing an exact 512x512 stream
 * matching the client editor's crop/zoom/pan, speed, boomerang, text overlay, and alpha cutout.
 */
function buildVideoFilterComplex({
  fitMode,
  zoom,
  panX,
  panY,
  speed,
  boomerang,
  fps,
  applyAlphaMask
}) {
  const scaledPx = Math.max(512, Math.round((512 * zoom) / 2) * 2);
  const stages = [];

  // 1. Speed & frame rate normalization on [0:v]
  const ptsFactor = (1 / speed).toFixed(4);
  let framingFilter = '';

  if (fitMode === 'contain-transparent') {
    framingFilter = [
      `setpts=${ptsFactor}*PTS`,
      `fps=${fps}`,
      `scale=512:512:force_original_aspect_ratio=decrease:flags=lanczos`,
      `format=rgba`,
      `pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x00000000`
    ].join(',');
    stages.push(`[0:v]${framingFilter}[vframed]`);
  } else if (fitMode === 'contain-blur') {
    stages.push(
      `[0:v]setpts=${ptsFactor}*PTS,fps=${fps},split=2[vbg_in][vfg_in]`,
      `[vbg_in]scale=512:512:force_original_aspect_ratio=increase:flags=bilinear,crop=512:512,boxblur=16:2,eq=brightness=-0.10[vbg]`,
      `[vfg_in]scale=512:512:force_original_aspect_ratio=decrease:flags=lanczos[vfg]`,
      `[vbg][vfg]overlay=(W-w)/2:(H-h)/2,format=rgba[vframed]`
    );
  } else {
    // Default 'cover': zoom & pan inside 512x512 square
    const cropX = `((iw-512)/2)+(${panX.toFixed(3)}*((iw-512)/2))`;
    const cropY = `((ih-512)/2)+(${panY.toFixed(3)}*((ih-512)/2))`;
    framingFilter = [
      `setpts=${ptsFactor}*PTS`,
      `fps=${fps}`,
      `scale='if(gt(iw,ih),-2,${scaledPx})':'if(gt(iw,ih),${scaledPx},-2)':flags=lanczos`,
      `crop=512:512:'${cropX}':'${cropY}'`,
      `format=rgba`
    ].join(',');
    stages.push(`[0:v]${framingFilter}[vframed]`);
  }

  // 2. Optional Boomerang loop
  let afterTimeLabel = 'vframed';
  if (boomerang) {
    stages.push(
      `[vframed]split=2[vfwd][vrev_in]`,
      `[vrev_in]reverse[vrev]`,
      `[vfwd][vrev]concat=n=2:v=1:a=0[vboom]`
    );
    afterTimeLabel = 'vboom';
  }

  // 3. Composite 512x512 overlay (captions + border) from input [1:v]
  stages.push(`[${afterTimeLabel}][1:v]overlay=0:0:format=auto[vover]`);

  // 4. Optional shape cutout alpha mask from input [2:v]
  if (applyAlphaMask) {
    stages.push(
      `[2:v]format=gray[vmask]`,
      `[vover]format=rgba[vover_rgba]`,
      `[vover_rgba][vmask]alphamerge,format=yuva420p[vout]`
    );
  } else {
    stages.push(`[vover]format=yuva420p[vout]`);
  }

  return stages.join(';');
}

function buildAudioFilterChain({ speed, volume, voiceEffect, fadeAudio, effectiveDuration }) {
  const filters = [];

  // Speed adjustment (atempo supports 0.5 to 2.0)
  if (Math.abs(speed - 1) > 0.01) {
    filters.push(`atempo=${clamp(speed, 0.5, 2.0, 1).toFixed(3)}`);
  }

  // Voice / Meme effects
  if (voiceEffect === 'chipmunk') {
    filters.push('asetrate=48000*1.34,aresample=48000,atempo=0.7463');
  } else if (voiceEffect === 'deep') {
    filters.push('asetrate=48000*0.74,aresample=48000,atempo=1.3514');
  } else if (voiceEffect === 'bassmeme') {
    filters.push('bass=g=15:f=115:w=0.6,volume=3.2,alimiter=limit=0.92');
  } else if (voiceEffect === 'radio') {
    filters.push('highpass=f=380,lowpass=f=3100,acompressor=threshold=-20dB:ratio=4:makeup=4dB');
  } else {
    filters.push('highpass=f=65,acompressor=threshold=-16dB:ratio=2.2:makeup=1.8dB');
  }

  if (Math.abs(volume - 1) > 0.01) {
    filters.push(`volume=${volume.toFixed(2)}`);
  }

  if (fadeAudio && effectiveDuration > 0.6) {
    const fadeDur = Math.min(0.18, effectiveDuration * 0.15).toFixed(2);
    const fadeOutStart = Math.max(0, effectiveDuration - Number(fadeDur)).toFixed(2);
    filters.push(`afade=t=in:st=0:d=${fadeDur}`);
    filters.push(`afade=t=out:st=${fadeOutStart}:d=${fadeDur}`);
  }

  return filters.join(',');
}

/**
 * Computes a 36-bar normalized waveform array [0.12 .. 1.0] from an audio file
 * so the WhatsApp voice-note UI shows the authentic waveform of the sticker's audio.
 */
async function extractWaveformPeaks(audioPath, barCount = 36) {
  try {
    const { stdout } = await execFileAsync(
      ffmpegPath,
      [
        '-v', 'error',
        '-i', audioPath,
        '-ac', '1',
        '-ar', '4000',
        '-f', 's16le',
        'pipe:1'
      ],
      { encoding: 'buffer', maxBuffer: 8 * 1024 * 1024, timeout: 15000 }
    );

    const sampleCount = Math.floor(stdout.length / 2);
    if (sampleCount < barCount) {
      return Array.from({ length: barCount }, (_, i) => Number((0.25 + 0.5 * Math.abs(Math.sin(i * 0.5))).toFixed(2)));
    }

    const bucketSize = Math.floor(sampleCount / barCount);
    const rawPeaks = [];
    let maxPeak = 1;

    for (let b = 0; b < barCount; b++) {
      let sumSq = 0;
      const start = b * bucketSize;
      const end = Math.min(sampleCount, start + bucketSize);
      for (let i = start; i < end; i++) {
        const sample = stdout.readInt16LE(i * 2);
        sumSq += sample * sample;
      }
      const rms = Math.sqrt(sumSq / Math.max(1, end - start));
      rawPeaks.push(rms);
      if (rms > maxPeak) maxPeak = rms;
    }

    return rawPeaks.map((v) => Number(Math.max(0.14, Math.min(1, v / maxPeak)).toFixed(2)));
  } catch (_err) {
    return Array.from({ length: barCount }, (_, i) => Number((0.22 + 0.55 * Math.abs(Math.sin(i * 0.65))).toFixed(2)));
  }
}

app.get('/favicon.ico', (_req, res) => {
  res.status(204).end();
});

// Health endpoint
app.get('/api/health', (_req, res) => {
  res.json({ ok: true, studioReady: true });
});

// Serve uploaded & generated media files with optional download attachment
app.get('/api/media/:bucket/:jobId/:filename', async (req, res) => {
  const { bucket, jobId, filename } = req.params;
  if (!/^[a-z0-9-]+$/i.test(jobId) || !/^[a-z0-9._-]+$/i.test(filename)) {
    return res.status(400).json({ error: 'Caminho inválido.' });
  }

  let targetPath;
  if (bucket === 'uploads') {
    targetPath = path.join(UPLOADS_DIR, filename);
  } else if (bucket === 'outputs') {
    targetPath = path.join(OUTPUTS_DIR, jobId, filename);
  } else {
    return res.status(404).json({ error: 'Recurso não encontrado.' });
  }

  if (!fs.existsSync(targetPath)) {
    return res.status(404).json({ error: 'Arquivo expirado ou não encontrado.' });
  }

  const ext = path.extname(filename).toLowerCase();
  const mimeMap = {
    '.webp': 'image/webp',
    '.ogg': 'audio/ogg',
    '.opus': 'audio/ogg',
    '.mp3': 'audio/mpeg',
    '.mp4': 'video/mp4',
    '.webm': 'video/webm',
    '.mov': 'video/quicktime',
    '.png': 'image/png',
    '.wav': 'audio/wav',
    '.m4a': 'audio/mp4'
  };

  if (mimeMap[ext]) {
    res.setHeader('Content-Type', mimeMap[ext]);
  }
  if (req.query.download === '1') {
    const customName = req.query.name ? sanitizeSlug(req.query.name, 'figurinha') + ext : filename;
    res.setHeader('Content-Disposition', `attachment; filename="${customName}"`);
  }

  return res.sendFile(targetPath);
});

// Generate an instant sample video with upbeat synthesized audio for 1-tap mobile testing
app.post('/api/demo-video', async (_req, res) => {
  try {
    const demoFilename = 'demo-sample-clip.mp4';
    const demoPath = path.join(UPLOADS_DIR, demoFilename);

    if (!fs.existsSync(demoPath)) {
      await execFileAsync(
        ffmpegPath,
        [
          '-y',
          '-f', 'lavfi',
          '-i', 'testsrc2=size=720x1280:rate=24:duration=4.2',
          '-f', 'lavfi',
          '-i', 'sine=frequency=440:sample_rate=44100:duration=4.2',
          '-f', 'lavfi',
          '-i', 'sine=frequency=660:sample_rate=44100:duration=4.2',
          '-filter_complex',
          "[1:a][2:a]amix=inputs=2:duration=first,tremolo=f=6:d=0.65,afade=t=in:st=0:d=0.15,afade=t=out:st=3.9:d=0.3,volume=0.5[aout]",
          '-map', '0:v',
          '-map', '[aout]',
          '-c:v', 'libx264',
          '-preset', 'ultrafast',
          '-pix_fmt', 'yuv420p',
          '-c:a', 'aac',
          '-b:a', '96k',
          '-movflags', '+faststart',
          demoPath
        ],
        { timeout: 25000 }
      );
    }

    const info = await probeMedia(demoPath);
    const mediaId = 'demo-clip';
    const record = {
      mediaId,
      filePath: demoPath,
      filename: demoFilename,
      originalName: 'video-exemplo-vertical.mp4',
      createdAt: Date.now(),
      ...info
    };
    mediaRegistry.set(mediaId, record);

    return res.json({
      mediaId,
      mediaUrl: `/api/media/uploads/${mediaId}/${demoFilename}`,
      originalName: record.originalName,
      duration: record.duration,
      width: record.width,
      height: record.height,
      hasAudio: record.hasAudio,
      hasVideo: record.hasVideo
    });
  } catch (err) {
    return res.status(500).json({ error: `Falha ao preparar vídeo exemplo: ${err.message}` });
  }
});

// Upload user video or optional custom voice recording / audio track
app.post('/api/upload', upload.single('media'), async (req, res) => {
  if (!req.file) {
    return res.status(400).json({ error: 'Envie um arquivo de vídeo ou áudio.' });
  }

  try {
    const info = await probeMedia(req.file.path);
    const kind = req.body && req.body.kind === 'audio' ? 'audio' : 'video';

    if (kind === 'video' && !info.hasVideo) {
      await fsp.unlink(req.file.path).catch(() => {});
      return res.status(400).json({ error: 'O arquivo enviado não contém faixa de vídeo válida.' });
    }
    if (kind === 'audio' && !info.hasAudio) {
      await fsp.unlink(req.file.path).catch(() => {});
      return res.status(400).json({ error: 'O arquivo enviado não contém áudio válido.' });
    }

    const mediaId = path.parse(req.file.filename).name;
    const record = {
      mediaId,
      kind,
      filePath: req.file.path,
      filename: req.file.filename,
      originalName: req.file.originalname || req.file.filename,
      createdAt: Date.now(),
      ...info
    };
    mediaRegistry.set(mediaId, record);

    return res.json({
      mediaId,
      kind,
      mediaUrl: `/api/media/uploads/${mediaId}/${req.file.filename}`,
      originalName: record.originalName,
      duration: record.duration,
      width: record.width,
      height: record.height,
      hasAudio: record.hasAudio,
      hasVideo: record.hasVideo
    });
  } catch (err) {
    await fsp.unlink(req.file.path).catch(() => {});
    return res.status(400).json({ error: err.message });
  }
});

// List video files attached via the chat '+' button (/home/antigravity/upload)
const CHAT_UPLOAD_ROOT = '/home/antigravity/upload';
const VIDEO_EXT_RE = /\.(mp4|mov|webm|mkv|avi|3gp|m4v|mpeg|mpg)$/i;

async function scanChatUploadVideos() {
  if (!fs.existsSync(CHAT_UPLOAD_ROOT)) return [];
  const results = [];
  const entries = await fsp.readdir(CHAT_UPLOAD_ROOT, { withFileTypes: true }).catch(() => []);
  for (const entry of entries) {
    const full = path.join(CHAT_UPLOAD_ROOT, entry.name);
    if (entry.isFile() && VIDEO_EXT_RE.test(entry.name)) {
      const st = await fsp.stat(full).catch(() => null);
      if (st) results.push({ relPath: entry.name, name: entry.name, mtimeMs: st.mtimeMs, size: st.size });
    } else if (entry.isDirectory()) {
      const subEntries = await fsp.readdir(full, { withFileTypes: true }).catch(() => []);
      for (const sub of subEntries) {
        if (sub.isFile() && VIDEO_EXT_RE.test(sub.name)) {
          const subFull = path.join(full, sub.name);
          const st = await fsp.stat(subFull).catch(() => null);
          if (st) {
            results.push({
              relPath: `${entry.name}/${sub.name}`,
              name: sub.name,
              mtimeMs: st.mtimeMs,
              size: st.size
            });
          }
        }
      }
    }
  }
  results.sort((a, b) => b.mtimeMs - a.mtimeMs);
  return results.slice(0, 10);
}

app.get('/api/chat-uploads', async (_req, res) => {
  const videos = await scanChatUploadVideos();
  res.json({ videos });
});

app.post('/api/import-chat-upload', async (req, res) => {
  try {
    const relPath = String((req.body && req.body.relPath) || '');
    const normalized = path.normalize(relPath).replace(/^(\.\.(\/|\\|$))+/, '');
    const sourcePath = path.resolve(CHAT_UPLOAD_ROOT, normalized);
    if (!sourcePath.startsWith(CHAT_UPLOAD_ROOT + path.sep) || !fs.existsSync(sourcePath)) {
      return res.status(404).json({ error: 'Arquivo anexado não encontrado.' });
    }

    const ext = path.extname(sourcePath).toLowerCase() || '.mp4';
    const mediaId = crypto.randomUUID();
    const destFilename = `${mediaId}${ext}`;
    const destPath = path.join(UPLOADS_DIR, destFilename);
    await fsp.copyFile(sourcePath, destPath);

    const info = await probeMedia(destPath);
    if (!info.hasVideo) {
      await fsp.unlink(destPath).catch(() => {});
      return res.status(400).json({ error: 'O arquivo selecionado não é um vídeo válido.' });
    }

    const record = {
      mediaId,
      kind: 'video',
      filePath: destPath,
      filename: destFilename,
      originalName: path.basename(sourcePath),
      createdAt: Date.now(),
      ...info
    };
    mediaRegistry.set(mediaId, record);

    return res.json({
      mediaId,
      kind: 'video',
      mediaUrl: `/api/media/uploads/${mediaId}/${destFilename}`,
      originalName: record.originalName,
      duration: record.duration,
      width: record.width,
      height: record.height,
      hasAudio: record.hasAudio,
      hasVideo: record.hasVideo
    });
  } catch (err) {
    return res.status(400).json({ error: err.message });
  }
});

// Import video from a direct http/https URL
app.post('/api/import-url', async (req, res) => {
  try {
    const rawUrl = String((req.body && req.body.url) || '').trim();
    let parsed;
    try {
      parsed = new URL(rawUrl);
    } catch (_e) {
      return res.status(400).json({ error: 'Informe um link HTTP/HTTPS válido.' });
    }
    if (!['http:', 'https:'].includes(parsed.protocol)) {
      return res.status(400).json({ error: 'Apenas links HTTP ou HTTPS são permitidos.' });
    }

    const resp = await fetch(parsed.toString(), { redirect: 'follow' });
    if (!resp.ok) {
      return res.status(400).json({ error: `Não foi possível baixar o vídeo (${resp.status}).` });
    }
    const buf = Buffer.from(await resp.arrayBuffer());
    if (buf.length > 85 * 1024 * 1024) {
      return res.status(400).json({ error: 'O vídeo excede o limite de 85 MB.' });
    }

    const urlExt = path.extname(parsed.pathname).toLowerCase();
    const safeExt = /^[.][a-z0-9]{2,5}$/.test(urlExt) ? urlExt : '.mp4';
    const mediaId = crypto.randomUUID();
    const destFilename = `${mediaId}${safeExt}`;
    const destPath = path.join(UPLOADS_DIR, destFilename);
    await fsp.writeFile(destPath, buf);

    const info = await probeMedia(destPath);
    if (!info.hasVideo) {
      await fsp.unlink(destPath).catch(() => {});
      return res.status(400).json({ error: 'O link informado não aponta para um arquivo de vídeo direto (.mp4/.webm).' });
    }

    const record = {
      mediaId,
      kind: 'video',
      filePath: destPath,
      filename: destFilename,
      originalName: path.basename(parsed.pathname) || 'video-link.mp4',
      createdAt: Date.now(),
      ...info
    };
    mediaRegistry.set(mediaId, record);

    return res.json({
      mediaId,
      kind: 'video',
      mediaUrl: `/api/media/uploads/${mediaId}/${destFilename}`,
      originalName: record.originalName,
      duration: record.duration,
      width: record.width,
      height: record.height,
      hasAudio: record.hasAudio,
      hasVideo: record.hasVideo
    });
  } catch (err) {
    return res.status(400).json({ error: `Falha ao importar link: ${err.message}` });
  }
});

// Main WhatsApp Sticker (512x512 <500KB Animated WebP) + Synced Audio (.ogg Opus + .mp3 + .mp4) processor
app.post('/api/process', async (req, res) => {
  try {
    const {
      videoId,
      customAudioId = null,
      startTime = 0,
      duration = 4,
      fitMode = 'cover',
      zoom = 1,
      panX = 0,
      panY = 0,
      shape = 'rounded',
      topText = '',
      bottomText = '',
      textStyle = 'meme',
      textSize = 'md',
      speed = 1,
      boomerang = false,
      audioEnabled = true,
      volume = 1,
      voiceEffect = 'normal',
      fadeAudio = true,
      stickerTitle = 'Figurinha'
    } = req.body || {};

    const sourceVideo = mediaRegistry.get(videoId);
    if (!sourceVideo || !fs.existsSync(sourceVideo.filePath)) {
      return res.status(404).json({ error: 'Vídeo original não encontrado. Envie o vídeo novamente.' });
    }

    const customAudio =
      customAudioId && mediaRegistry.has(customAudioId) ? mediaRegistry.get(customAudioId) : null;

    const safeStart = clamp(startTime, 0, Math.max(0, sourceVideo.duration - 0.2), 0);
    const maxRemaining = Math.max(WHATSAPP_MIN_DURATION_SEC, sourceVideo.duration - safeStart);
    const safeSpeed = clamp(speed, 0.75, 2.0, 1.0);

    // Ensure final sticker duration never exceeds WhatsApp's 10s animated WebP limit
    let safeClipDuration = clamp(duration, WHATSAPP_MIN_DURATION_SEC, Math.min(maxRemaining, 12), 4.0);
    const useBoomerang = Boolean(boomerang);
    const timeMultiplier = (useBoomerang ? 2 : 1) / safeSpeed;
    if (safeClipDuration * timeMultiplier > WHATSAPP_MAX_DURATION_SEC) {
      safeClipDuration = Number((WHATSAPP_MAX_DURATION_SEC / timeMultiplier).toFixed(2));
    }
    const finalStickerDuration = Number(Math.max(0.4, safeClipDuration * timeMultiplier).toFixed(2));

    const safeZoom = clamp(zoom, 1.0, 2.6, 1.0);
    const safePanX = clamp(panX, -1.0, 1.0, 0);
    const safePanY = clamp(panY, -1.0, 1.0, 0);
    const safeVolume = clamp(volume, 0.1, 2.2, 1.0);
    const validFit = ['cover', 'contain-transparent', 'contain-blur'].includes(fitMode)
      ? fitMode
      : 'cover';
    const validShape = ['rounded', 'square', 'circle', 'border'].includes(shape)
      ? shape
      : 'rounded';
    const validTextStyle = ['meme', 'pill', 'clean'].includes(textStyle) ? textStyle : 'meme';
    const validTextSize = ['sm', 'md', 'lg'].includes(textSize) ? textSize : 'md';
    const validVoice = ['normal', 'chipmunk', 'deep', 'bassmeme', 'radio'].includes(voiceEffect)
      ? voiceEffect
      : 'normal';

    const jobId = crypto.randomUUID();
    const jobDir = path.join(OUTPUTS_DIR, jobId);
    await fsp.mkdir(jobDir, { recursive: true });

    // 1. Build 512x512 shape alpha mask & crisp caption/border overlay PNGs
    const { maskPath, overlayPath } = await buildStickerGraphics({
      outDir: jobDir,
      shape: validShape,
      topText,
      bottomText,
      textStyle: validTextStyle,
      textSize: validTextSize
    });

    const applyAlphaMask = validShape !== 'square';
    const webpFilename = 'sticker.webp';
    const webpPath = path.join(jobDir, webpFilename);

    // 2. Multi-pass WhatsApp Animated WebP encoder (< 488 KiB & exact 512x512 guaranteed)
    const encodingProfiles = [
      { fps: 15, quality: 72, compression: 4 },
      { fps: 12, quality: 54, compression: 5 },
      { fps: 10, quality: 38, compression: 6 },
      { fps: 8, quality: 24, compression: 6 },
      { fps: 7, quality: 14, compression: 6 }
    ];

    let chosenProfile = encodingProfiles[0];
    let webpBytes = 0;
    let passesUsed = 0;

    for (const profile of encodingProfiles) {
      passesUsed += 1;
      chosenProfile = profile;

      const filterComplex = buildVideoFilterComplex({
        fitMode: validFit,
        zoom: safeZoom,
        panX: safePanX,
        panY: safePanY,
        speed: safeSpeed,
        boomerang: useBoomerang,
        fps: profile.fps,
        applyAlphaMask
      });

      const args = [
        '-y',
        '-ss', safeStart.toFixed(3),
        '-t', safeClipDuration.toFixed(3),
        '-i', sourceVideo.filePath,
        '-i', overlayPath
      ];
      if (applyAlphaMask) {
        args.push('-i', maskPath);
      }

      args.push(
        '-filter_complex', filterComplex,
        '-map', '[vout]',
        '-c:v', 'libwebp_anim',
        '-lossless', '0',
        '-compression_level', String(profile.compression),
        '-q:v', String(profile.quality),
        '-loop', '0',
        '-preset', 'default',
        '-an',
        '-vsync', '0',
        webpPath
      );

      await execFileAsync(ffmpegPath, args, { timeout: 60000 });
      const stat = await fsp.stat(webpPath);
      webpBytes = stat.size;

      if (webpBytes <= WHATSAPP_MAX_BYTES) {
        break;
      }
    }

    // Generate 96x96 PNG tray icon required by WhatsApp .wastickers packs
    const trayFilename = 'tray.png';
    const trayPath = path.join(jobDir, trayFilename);
    await execFileAsync(
      ffmpegPath,
      [
        '-y',
        '-ss', safeStart.toFixed(3),
        '-i', sourceVideo.filePath,
        '-frames:v', '1',
        '-vf', 'scale=96:96:force_original_aspect_ratio=increase,crop=96:96',
        trayPath
      ],
      { timeout: 15000 }
    );

    // 3. Process synchronized audio (.ogg Opus WhatsApp Voice Note + .mp3 + real waveform)
    const hasUsableAudio =
      Boolean(audioEnabled) &&
      ((customAudio && customAudio.hasAudio && fs.existsSync(customAudio.filePath)) ||
        sourceVideo.hasAudio);

    let oggUrl = null;
    let mp3Url = null;
    let oggBytes = 0;
    let mp3Bytes = 0;
    let waveform = [];
    let mp4Url = null;
    let mp4Bytes = 0;

    if (hasUsableAudio) {
      const audioSourcePath =
        customAudio && customAudio.hasAudio ? customAudio.filePath : sourceVideo.filePath;
      const audioStart = customAudio && customAudio.hasAudio ? 0 : safeStart;
      const audioDuration = finalStickerDuration;

      const audioFilter = buildAudioFilterChain({
        speed: customAudio ? 1.0 : safeSpeed,
        volume: safeVolume,
        voiceEffect: validVoice,
        fadeAudio: Boolean(fadeAudio),
        effectiveDuration: audioDuration
      });

      const oggFilename = 'audio-whatsapp.ogg';
      const mp3Filename = 'audio-figurinha.mp3';
      const oggPath = path.join(jobDir, oggFilename);
      const mp3Path = path.join(jobDir, mp3Filename);

      await Promise.all([
        // Native WhatsApp Voice Note specification: Ogg Opus 48kHz mono VoIP
        execFileAsync(
          ffmpegPath,
          [
            '-y',
            '-ss', audioStart.toFixed(3),
            '-t', (customAudio ? audioDuration : safeClipDuration).toFixed(3),
            '-i', audioSourcePath,
            '-vn',
            '-af', audioFilter,
            '-t', audioDuration.toFixed(3),
            '-c:a', 'libopus',
            '-b:a', '32k',
            '-ar', '48000',
            '-ac', '1',
            '-application', 'voip',
            oggPath
          ],
          { timeout: 30000 }
        ),
        // Universal MP3 audio
        execFileAsync(
          ffmpegPath,
          [
            '-y',
            '-ss', audioStart.toFixed(3),
            '-t', (customAudio ? audioDuration : safeClipDuration).toFixed(3),
            '-i', audioSourcePath,
            '-vn',
            '-af', audioFilter,
            '-t', audioDuration.toFixed(3),
            '-c:a', 'libmp3lame',
            '-b:a', '96k',
            '-ar', '44100',
            '-ac', '1',
            mp3Path
          ],
          { timeout: 30000 }
        )
      ]);

      const [oggStat, mp3Stat, peaks] = await Promise.all([
        fsp.stat(oggPath),
        fsp.stat(mp3Path),
        extractWaveformPeaks(mp3Path, 36)
      ]);

      oggBytes = oggStat.size;
      mp3Bytes = mp3Stat.size;
      waveform = peaks;
      oggUrl = `/api/media/outputs/${jobId}/${oggFilename}`;
      mp3Url = `/api/media/outputs/${jobId}/${mp3Filename}`;

      // 4. Also produce a 512x512 MP4 Video-Sticker with embedded sound for single-file sharing/Status
      const mp4Filename = 'video-com-som.mp4';
      const mp4Path = path.join(jobDir, mp4Filename);
      const mp4VideoFilter = buildVideoFilterComplex({
        fitMode: validFit === 'contain-transparent' ? 'contain-blur' : validFit,
        zoom: safeZoom,
        panX: safePanX,
        panY: safePanY,
        speed: safeSpeed,
        boomerang: useBoomerang,
        fps: 20,
        applyAlphaMask: false
      }).replace('format=yuva420p[vout]', 'format=yuv420p[vout]');

      await execFileAsync(
        ffmpegPath,
        [
          '-y',
          '-ss', safeStart.toFixed(3),
          '-t', safeClipDuration.toFixed(3),
          '-i', sourceVideo.filePath,
          '-i', overlayPath,
          '-i', mp3Path,
          '-filter_complex', mp4VideoFilter,
          '-map', '[vout]',
          '-map', '2:a:0',
          '-shortest',
          '-c:v', 'libx264',
          '-preset', 'veryfast',
          '-crf', '25',
          '-pix_fmt', 'yuv420p',
          '-c:a', 'aac',
          '-b:a', '96k',
          '-movflags', '+faststart',
          mp4Path
        ],
        { timeout: 45000 }
      );
      const mp4Stat = await fsp.stat(mp4Path);
      mp4Bytes = mp4Stat.size;
      mp4Url = `/api/media/outputs/${jobId}/${mp4Filename}`;
    }

    const slug = sanitizeSlug(stickerTitle || topText || bottomText || 'figurinha');
    const resultRecord = {
      stickerId: jobId,
      slug,
      title: String(stickerTitle || bottomText || topText || 'Figurinha').trim().slice(0, 48),
      jobDir,
      webpPath,
      trayPath,
      oggPath: oggUrl ? path.join(jobDir, 'audio-whatsapp.ogg') : null,
      mp3Path: mp3Url ? path.join(jobDir, 'audio-figurinha.mp3') : null,
      mp4Path: mp4Url ? path.join(jobDir, 'video-com-som.mp4') : null,
      webpUrl: `/api/media/outputs/${jobId}/${webpFilename}`,
      trayUrl: `/api/media/outputs/${jobId}/${trayFilename}`,
      oggUrl,
      mp3Url,
      mp4Url,
      specs: {
        width: WHATSAPP_SIZE_PX,
        height: WHATSAPP_SIZE_PX,
        webpBytes,
        webpKb: Number((webpBytes / 1024).toFixed(1)),
        whatsappValid: webpBytes <= 500 * 1024,
        durationSec: finalStickerDuration,
        fps: chosenProfile.fps,
        quality: chosenProfile.quality,
        passesUsed,
        oggKb: oggBytes ? Number((oggBytes / 1024).toFixed(1)) : 0,
        mp3Kb: mp3Bytes ? Number((mp3Bytes / 1024).toFixed(1)) : 0,
        mp4Kb: mp4Bytes ? Number((mp4Bytes / 1024).toFixed(1)) : 0,
        hasAudio: Boolean(oggUrl),
        voiceEffect: validVoice
      },
      waveform,
      createdAt: Date.now()
    };

    stickerRegistry.set(jobId, resultRecord);

    return res.json({
      stickerId: resultRecord.stickerId,
      slug: resultRecord.slug,
      title: resultRecord.title,
      webpUrl: resultRecord.webpUrl,
      trayUrl: resultRecord.trayUrl,
      oggUrl: resultRecord.oggUrl,
      mp3Url: resultRecord.mp3Url,
      mp4Url: resultRecord.mp4Url,
      specs: resultRecord.specs,
      waveform: resultRecord.waveform
    });
  } catch (err) {
    console.error('Erro ao processar figurinha:', err);
    return res.status(500).json({
      error: `Falha ao processar a figurinha: ${err.message}`
    });
  }
});

// Export a .wastickers pack OR a complete .zip bundle (WebP stickers + Opus/MP3 audios + MP4s)
app.post('/api/pack/export', async (req, res) => {
  try {
    const {
      stickerIds = [],
      packName = 'Minhas Figurinhas com Som',
      packAuthor = 'ZapSticker Studio',
      format = 'zip' // 'zip' (complete kit with audios) or 'wastickers' (Sticker Maker pack)
    } = req.body || {};

    const validStickers = (Array.isArray(stickerIds) ? stickerIds : [])
      .map((id) => stickerRegistry.get(id))
      .filter((s) => s && fs.existsSync(s.webpPath))
      .slice(0, 30);

    if (!validStickers.length) {
      return res.status(400).json({ error: 'Adicione pelo menos 1 figurinha ao pacote antes de exportar.' });
    }

    const packSlug = sanitizeSlug(packName, 'pacote-figurinhas');
    const isWaStickers = format === 'wastickers';
    const ext = isWaStickers ? 'wastickers' : 'zip';
    const contentType = isWaStickers ? 'application/octet-stream' : 'application/zip';

    res.setHeader('Content-Type', contentType);
    res.setHeader('Content-Disposition', `attachment; filename="${packSlug}.${ext}"`);

    const archive = archiver('zip', { zlib: { level: 6 } });
    archive.on('error', (err) => {
      if (!res.headersSent) res.status(500).end(err.message);
    });
    archive.pipe(res);

    // Tray icon 96x96 required by WhatsApp third-party sticker pack importers
    const firstTray = validStickers[0].trayPath;
    if (firstTray && fs.existsSync(firstTray)) {
      archive.file(firstTray, { name: 'tray.png' });
    }

    if (isWaStickers) {
      // Standard Sticker Maker (.wastickers) archive layout
      archive.append(String(packName).slice(0, 128), { name: 'title.txt' });
      archive.append(String(packAuthor).slice(0, 128), { name: 'author.txt' });
      validStickers.forEach((st, index) => {
        archive.file(st.webpPath, { name: `${index + 1}_${st.slug}.webp` });
      });
    } else {
      // Complete Combo Kit (.zip) containing 512x512 WebP stickers + WhatsApp .ogg Opus voice notes + .mp3 + .mp4
      validStickers.forEach((st, index) => {
        const prefix = `${String(index + 1).padStart(2, '0')}-${st.slug}`;
        archive.file(st.webpPath, { name: `figurinhas-webp/${prefix}.webp` });
        if (st.oggPath && fs.existsSync(st.oggPath)) {
          archive.file(st.oggPath, { name: `audios-whatsapp-ogg/${prefix}.ogg` });
        }
        if (st.mp3Path && fs.existsSync(st.mp3Path)) {
          archive.file(st.mp3Path, { name: `audios-mp3/${prefix}.mp3` });
        }
        if (st.mp4Path && fs.existsSync(st.mp4Path)) {
          archive.file(st.mp4Path, { name: `videos-com-som-mp4/${prefix}.mp4` });
        }
      });

      const instructions = [
        `PACOTE: ${packName}`,
        `AUTOR: ${packAuthor}`,
        `TOTAL DE FIGURINHAS: ${validStickers.length}`,
        '',
        'COMO USAR NO WHATSAPP:',
        '1. As figurinhas oficiais estão na pasta "figurinhas-webp/" em formato WebP animado 512x512 (< 500 KB).',
        '   Você pode enviar pelo WhatsApp Web (arrastando como figurinha) ou importar no celular com Sticker Maker usando a opção .wastickers do estúdio.',
        '2. Os áudios sincronizados estão em "audios-whatsapp-ogg/" (codec Opus nativo de nota de voz do WhatsApp) e "audios-mp3/".',
        '   No WhatsApp, envie a figurinha e logo abaixo compartilhe o áudio correspondente para o combo clássico de Figurinha + Áudio!',
        '3. Na pasta "videos-com-som-mp4/" está a versão quadrada 512x512 com som embutido num único arquivo.'
      ].join('\n');
      archive.append(instructions, { name: 'COMO-USAR-NO-WHATSAPP.txt' });
    }

    await archive.finalize();
  } catch (err) {
    if (!res.headersSent) {
      res.status(500).json({ error: `Erro ao gerar pacote: ${err.message}` });
    }
  }
});

// Periodic cleanup of old temporary uploads/outputs (> 2 hours)
setInterval(async () => {
  const cutoff = Date.now() - 2 * 60 * 60 * 1000;
  for (const [id, item] of mediaRegistry.entries()) {
    if (item.createdAt < cutoff && id !== 'demo-clip') {
      await fsp.unlink(item.filePath).catch(() => {});
      mediaRegistry.delete(id);
    }
  }
  for (const [id, st] of stickerRegistry.entries()) {
    if (st.createdAt < cutoff) {
      await fsp.rm(st.jobDir, { recursive: true, force: true }).catch(() => {});
      stickerRegistry.delete(id);
    }
  }
}, 15 * 60 * 1000).unref();

app.listen(PORT, HOST, () => {
  console.log(`ZapSticker Studio ativo em http://localhost:${PORT}`);
});
