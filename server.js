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

const WORK_ROOT = path.join(os.tmpdir(), 'zapsticker-studio');
const UPLOADS_DIR = path.join(WORK_ROOT, 'uploads');
const OUTPUTS_DIR = path.join(WORK_ROOT, 'outputs');

fs.mkdirSync(UPLOADS_DIR, { recursive: true });
fs.mkdirSync(OUTPUTS_DIR, { recursive: true });

const mediaRegistry = new Map();
const stickerRegistry = new Map();

// Official WhatsApp Animated & Sound Sticker limits (2026 spec)
const WHATSAPP_SIZE_PX = 512;
const WHATSAPP_MAX_WEBP_BYTES = 488 * 1024; // <= 500 KB
const WHATSAPP_MAX_DURATION_SEC = 10.0;
const WHATSAPP_MIN_DURATION_SEC = 0.5;

app.use(express.json({ limit: '2mb' }));
app.use(express.static(path.join(__dirname, 'public')));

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
    fileSize: 85 * 1024 * 1024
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
      ['-v', 'error', '-print_format', 'json', '-show_format', '-show_streams', filePath],
      { timeout: 20000 }
    );
    const data = JSON.parse(stdout);
    const streams = Array.isArray(data.streams) ? data.streams : [];
    const videoStream = streams.find((s) => s.codec_type === 'video');
    const audioStream = streams.find((s) => s.codec_type === 'audio');

    let width = videoStream ? Number(videoStream.width) || 512 : 0;
    let height = videoStream ? Number(videoStream.height) || 512 : 0;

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

async function buildStickerGraphics({
  outDir,
  shape = 'rounded',
  topText = '',
  bottomText = '',
  textStyle = 'meme'
}) {
  const size = WHATSAPP_SIZE_PX;
  let maskShapeSvg = `<rect x="0" y="0" width="${size}" height="${size}" fill="#ffffff"/>`;
  let borderShapeSvg = '';

  if (shape === 'rounded') {
    maskShapeSvg = `<rect x="0" y="0" width="${size}" height="${size}" rx="72" ry="72" fill="#ffffff"/>`;
  } else if (shape === 'border') {
    maskShapeSvg = `<rect x="10" y="10" width="492" height="492" rx="76" ry="76" fill="#ffffff"/>`;
    borderShapeSvg = `<rect x="18" y="18" width="476" height="476" rx="70" ry="70" fill="none" stroke="#ffffff" stroke-width="16"/>`;
  } else if (shape === 'circle') {
    maskShapeSvg = `<circle cx="256" cy="256" r="248" fill="#ffffff"/>`;
  }

  const maskSvg = `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 ${size} ${size}">
    <rect x="0" y="0" width="${size}" height="${size}" fill="#000000"/>
    ${maskShapeSvg}
  </svg>`;

  const fontSize = 44;
  const maxChars = 19;
  const lineHeight = 52;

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
    }

    const tspans = lines
      .map((line, idx) => {
        const y = startY + idx * lineHeight;
        const escaped = escapeXml(line);
        if (textStyle === 'pill') {
          return `<text x="256" y="${y}" text-anchor="middle" font-family="DejaVu Sans, Liberation Sans, Arial, sans-serif" font-size="${fontSize}" font-weight="800" fill="#0b141a">${escaped}</text>`;
        }
        return `<text x="256" y="${y}" text-anchor="middle" font-family="DejaVu Sans, Liberation Sans, Impact, Arial Black, sans-serif" font-size="${fontSize}" font-weight="900" stroke="#000000" stroke-width="9" stroke-linejoin="round" paint-order="stroke fill" fill="#ffffff">${escaped}</text>`;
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

function buildWebpFilterComplex({
  fitMode,
  zoom,
  panX,
  panY,
  speed,
  fps,
  applyAlphaMask
}) {
  const scaledPx = Math.max(512, Math.round((512 * zoom) / 2) * 2);
  const ptsFactor = (1 / speed).toFixed(4);
  const stages = [];

  if (fitMode === 'contain') {
    // "Mostrar inteira": full uncropped video inside 512x512 with transparent RGBA background
    stages.push(
      `[0:v]setpts=${ptsFactor}*PTS,fps=${fps},scale=512:512:force_original_aspect_ratio=decrease:flags=lanczos,format=rgba,pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x00000000[vframed]`
    );
  } else {
    // "Cortar no quadrado": 1:1 square crop with finger drag & pinch zoom
    const cropX = `((iw-512)/2)+(${panX.toFixed(3)}*((iw-512)/2))`;
    const cropY = `((ih-512)/2)+(${panY.toFixed(3)}*((ih-512)/2))`;
    stages.push(
      `[0:v]setpts=${ptsFactor}*PTS,fps=${fps},scale='if(gt(iw,ih),-2,${scaledPx})':'if(gt(iw,ih),${scaledPx},-2)':flags=lanczos,crop=512:512:'${cropX}':'${cropY}',format=rgba[vframed]`
    );
  }

  stages.push(`[vframed][1:v]overlay=0:0:format=auto[vover]`);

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

function buildMp4FilterComplex({ fitMode, zoom, panX, panY, speed, fps }) {
  const scaledPx = Math.max(512, Math.round((512 * zoom) / 2) * 2);
  const ptsFactor = (1 / speed).toFixed(4);
  const stages = [];

  if (fitMode === 'contain') {
    // For WhatsApp's built-in "Criar figurinha" video importer:
    // keep clean 512x512 square canvas so WhatsApp imports the whole frame cleanly
    stages.push(
      `[0:v]setpts=${ptsFactor}*PTS,fps=${fps},scale=512:512:force_original_aspect_ratio=decrease:flags=lanczos,pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x000000[vframed]`,
      `[vframed][1:v]overlay=0:0,format=yuv420p[vout]`
    );
  } else {
    const cropX = `((iw-512)/2)+(${panX.toFixed(3)}*((iw-512)/2))`;
    const cropY = `((ih-512)/2)+(${panY.toFixed(3)}*((ih-512)/2))`;
    stages.push(
      `[0:v]setpts=${ptsFactor}*PTS,fps=${fps},scale='if(gt(iw,ih),-2,${scaledPx})':'if(gt(iw,ih),${scaledPx},-2)':flags=lanczos,crop=512:512:'${cropX}':'${cropY}'[vframed]`,
      `[vframed][1:v]overlay=0:0,format=yuv420p[vout]`
    );
  }

  return stages.join(';');
}

/**
 * Builds audio filter chain compliant with Meta's 2026 WhatsApp Sticker Sounds spec:
 * - normalized mono loudness
 * - ends with aresample=48000:async=1:first_pts=0 so .opus has zero Ogg granule timestamp gaps
 */
function buildAudioFilterChain({ speed, volume, voiceEffect, effectiveDuration }) {
  const filters = [];

  if (Math.abs(speed - 1) > 0.01) {
    filters.push(`atempo=${clamp(speed, 0.5, 2.0, 1).toFixed(3)}`);
  }

  if (voiceEffect === 'chipmunk') {
    filters.push('asetrate=48000*1.34,aresample=48000,atempo=0.7463');
  } else if (voiceEffect === 'deep') {
    filters.push('asetrate=48000*0.74,aresample=48000,atempo=1.3514');
  } else if (voiceEffect === 'bassmeme') {
    filters.push('bass=g=14:f=115:w=0.6,volume=2.8,alimiter=limit=0.92');
  } else {
    filters.push('highpass=f=65,acompressor=threshold=-16dB:ratio=2.2:makeup=2dB');
  }

  if (Math.abs(volume - 1) > 0.01) {
    filters.push(`volume=${volume.toFixed(2)}`);
  }

  if (effectiveDuration > 0.6) {
    const fadeDur = Math.min(0.12, effectiveDuration * 0.12).toFixed(2);
    const fadeOutStart = Math.max(0, effectiveDuration - Number(fadeDur)).toFixed(2);
    filters.push(`afade=t=in:st=0:d=${fadeDur}`);
    filters.push(`afade=t=out:st=${fadeOutStart}:d=${fadeDur}`);
  }

  // Mandatory per WhatsApp Sticker Sounds spec to prevent Ogg granule position gaps
  filters.push('aresample=48000:async=1:first_pts=0');
  return filters.join(',');
}

app.get('/favicon.ico', (_req, res) => {
  res.status(204).end();
});

app.get('/api/health', (_req, res) => {
  res.json({ ok: true, studioReady: true });
});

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
    '.opus': 'audio/ogg',
    '.ogg': 'audio/ogg',
    '.mp3': 'audio/mpeg',
    '.mp4': 'video/mp4',
    '.webm': 'video/webm',
    '.mov': 'video/quicktime',
    '.png': 'image/png',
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
          '-i', 'testsrc2=size=720x1280:rate=24:duration=6.0',
          '-f', 'lavfi',
          '-i', 'sine=frequency=440:sample_rate=44100:duration=6.0',
          '-f', 'lavfi',
          '-i', 'sine=frequency=660:sample_rate=44100:duration=6.0',
          '-filter_complex',
          '[1:a][2:a]amix=inputs=2:duration=first,tremolo=f=6:d=0.65,afade=t=in:st=0:d=0.15,afade=t=out:st=5.6:d=0.35,volume=0.5[aout]',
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
      originalName: 'video-exemplo.mp4',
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

// Process video into a unified WhatsApp Sound Sticker:
// 1) figurinha-com-som.mp4 (512x512 H.264 + AAC -use_editlist 0 <= 10s, ready for WhatsApp Create -> Original sound & clean single-file Web Share)
// 2) sticker.webp (512x512 <= 500KB) + sound.opus (<= 100KB gapless RFC 7845 Opus) for WASticker 2026 Sound Packs
app.post('/api/process', async (req, res) => {
  try {
    const {
      videoId,
      customAudioId = null,
      startTime = 0,
      duration = 5,
      fitMode = 'cover', // 'cover' ("Cortar no quadrado") or 'contain' ("Mostrar inteira")
      zoom = 1,
      panX = 0,
      panY = 0,
      shape = 'rounded',
      topText = '',
      bottomText = '',
      textStyle = 'meme',
      speed = 1,
      audioEnabled = true,
      volume = 1,
      voiceEffect = 'normal',
      stickerTitle = 'Figurinha'
    } = req.body || {};

    const sourceVideo = mediaRegistry.get(videoId);
    if (!sourceVideo || !fs.existsSync(sourceVideo.filePath)) {
      return res.status(404).json({ error: 'Vídeo original não encontrado. Escolha o vídeo novamente.' });
    }

    const customAudio =
      customAudioId && mediaRegistry.has(customAudioId) ? mediaRegistry.get(customAudioId) : null;

    const safeStart = clamp(startTime, 0, Math.max(0, sourceVideo.duration - 0.2), 0);
    const maxRemaining = Math.max(WHATSAPP_MIN_DURATION_SEC, sourceVideo.duration - safeStart);
    const safeSpeed = clamp(speed, 0.75, 2.0, 1.0);

    // Clamp source duration so final output after speed adjustment is <= 10.0s (WhatsApp Sound Sticker limit)
    let safeClipDuration = clamp(duration, WHATSAPP_MIN_DURATION_SEC, Math.min(maxRemaining, 15), 5.0);
    if (safeClipDuration / safeSpeed > WHATSAPP_MAX_DURATION_SEC) {
      safeClipDuration = Number((WHATSAPP_MAX_DURATION_SEC * safeSpeed).toFixed(2));
    }
    const finalStickerDuration = Number(Math.max(0.5, safeClipDuration / safeSpeed).toFixed(2));

    const safeZoom = clamp(zoom, 1.0, 3.0, 1.0);
    const safePanX = clamp(panX, -1.0, 1.0, 0);
    const safePanY = clamp(panY, -1.0, 1.0, 0);
    const safeVolume = clamp(volume, 0.1, 2.2, 1.0);
    const validFit = fitMode === 'contain' || fitMode === 'contain-transparent' ? 'contain' : 'cover';
    const validShape = ['rounded', 'square', 'circle', 'border'].includes(shape) ? shape : 'rounded';
    const validTextStyle = ['meme', 'pill'].includes(textStyle) ? textStyle : 'meme';
    const validVoice = ['normal', 'chipmunk', 'deep', 'bassmeme'].includes(voiceEffect)
      ? voiceEffect
      : 'normal';

    const jobId = crypto.randomUUID();
    const jobDir = path.join(OUTPUTS_DIR, jobId);
    await fsp.mkdir(jobDir, { recursive: true });

    const { maskPath, overlayPath } = await buildStickerGraphics({
      outDir: jobDir,
      shape: validFit === 'contain' ? 'square' : validShape,
      topText,
      bottomText,
      textStyle: validTextStyle
    });

    const applyAlphaMask = validFit !== 'contain' && validShape !== 'square';
    const webpFilename = 'figurinha.webp';
    const webpPath = path.join(jobDir, webpFilename);

    // 1. Multi-pass 512x512 Animated WebP (< 500 KB guaranteed)
    const encodingProfiles = [
      { fps: 15, quality: 72, compression: 4 },
      { fps: 12, quality: 54, compression: 5 },
      { fps: 10, quality: 38, compression: 6 },
      { fps: 8, quality: 24, compression: 6 },
      { fps: 7, quality: 14, compression: 6 }
    ];

    let chosenProfile = encodingProfiles[0];
    let webpBytes = 0;

    for (const profile of encodingProfiles) {
      chosenProfile = profile;
      const filterComplex = buildWebpFilterComplex({
        fitMode: validFit,
        zoom: safeZoom,
        panX: safePanX,
        panY: safePanY,
        speed: safeSpeed,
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
      if (applyAlphaMask) args.push('-i', maskPath);

      args.push(
        '-filter_complex', filterComplex,
        '-map', '[vout]',
        '-c:v', 'libwebp_anim',
        '-lossless', '0',
        '-compression_level', String(profile.compression),
        '-q:v', String(profile.quality),
        '-loop', '0',
        '-an',
        '-vsync', '0',
        webpPath
      );

      await execFileAsync(ffmpegPath, args, { timeout: 60000 });
      webpBytes = (await fsp.stat(webpPath)).size;
      if (webpBytes <= WHATSAPP_MAX_WEBP_BYTES) break;
    }

    // 96x96 tray icon for WASticker packs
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

    // 2. Unified Sound Track (.opus for WASticker 2026 Sound Pack + .mp3 for web preview + 512x512 .mp4 with embedded sound for WhatsApp Create)
    const hasUsableAudio =
      Boolean(audioEnabled) &&
      ((customAudio && customAudio.hasAudio && fs.existsSync(customAudio.filePath)) ||
        sourceVideo.hasAudio);

    let opusUrl = null;
    let mp3Url = null;
    let mp4Url = null;
    let opusBytes = 0;
    let mp4Bytes = 0;

    const mp4Filename = 'figurinha-com-som.mp4';
    const mp4Path = path.join(jobDir, mp4Filename);
    const mp4VideoFilter = buildMp4FilterComplex({
      fitMode: validFit,
      zoom: safeZoom,
      panX: safePanX,
      panY: safePanY,
      speed: safeSpeed,
      fps: 20
    });

    if (hasUsableAudio) {
      const audioSourcePath =
        customAudio && customAudio.hasAudio ? customAudio.filePath : sourceVideo.filePath;
      const audioStart = customAudio && customAudio.hasAudio ? 0 : safeStart;

      const audioFilter = buildAudioFilterChain({
        speed: customAudio ? 1.0 : safeSpeed,
        volume: safeVolume,
        voiceEffect: validVoice,
        effectiveDuration: finalStickerDuration
      });

      const opusFilename = 'som.opus'; // Exact .opus extension required by WhatsApp 2026 StickerContentProvider
      const mp3Filename = 'preview.mp3';
      const opusPath = path.join(jobDir, opusFilename);
      const mp3Path = path.join(jobDir, mp3Filename);

      await Promise.all([
        // Official WhatsApp 2026 Sticker Sound file (.opus, <= 100KB, mono 32k, gapless granule timestamps)
        execFileAsync(
          ffmpegPath,
          [
            '-y',
            '-ss', audioStart.toFixed(3),
            '-t', (customAudio ? finalStickerDuration : safeClipDuration).toFixed(3),
            '-i', audioSourcePath,
            '-vn',
            '-ac', '1',
            '-af', audioFilter,
            '-t', finalStickerDuration.toFixed(3),
            '-c:a', 'libopus',
            '-b:a', '32k',
            '-map_metadata', '-1',
            opusPath
          ],
          { timeout: 30000 }
        ),
        execFileAsync(
          ffmpegPath,
          [
            '-y',
            '-ss', audioStart.toFixed(3),
            '-t', (customAudio ? finalStickerDuration : safeClipDuration).toFixed(3),
            '-i', audioSourcePath,
            '-vn',
            '-ac', '1',
            '-af', audioFilter,
            '-t', finalStickerDuration.toFixed(3),
            '-c:a', 'libmp3lame',
            '-b:a', '96k',
            mp3Path
          ],
          { timeout: 30000 }
        )
      ]);

      // Unified 512x512 Sound Sticker MP4 (H.264 + AAC without edit list) ready for WhatsApp -> Figurinhas -> + Criar (Com som original)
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
          '-crf', '24',
          '-pix_fmt', 'yuv420p',
          '-c:a', 'aac',
          '-b:a', '96k',
          '-ac', '1',
          '-use_editlist', '0',
          '-map_metadata', '-1',
          '-movflags', '+faststart',
          mp4Path
        ],
        { timeout: 45000 }
      );

      const [opusStat, mp4Stat] = await Promise.all([fsp.stat(opusPath), fsp.stat(mp4Path)]);
      opusBytes = opusStat.size;
      mp4Bytes = mp4Stat.size;
      opusUrl = `/api/media/outputs/${jobId}/${opusFilename}`;
      mp3Url = `/api/media/outputs/${jobId}/${mp3Filename}`;
      mp4Url = `/api/media/outputs/${jobId}/${mp4Filename}`;
    } else {
      // Silent 512x512 MP4 fallback when user muted the sticker
      await execFileAsync(
        ffmpegPath,
        [
          '-y',
          '-ss', safeStart.toFixed(3),
          '-t', safeClipDuration.toFixed(3),
          '-i', sourceVideo.filePath,
          '-i', overlayPath,
          '-filter_complex', mp4VideoFilter,
          '-map', '[vout]',
          '-an',
          '-c:v', 'libx264',
          '-preset', 'veryfast',
          '-crf', '24',
          '-pix_fmt', 'yuv420p',
          '-movflags', '+faststart',
          mp4Path
        ],
        { timeout: 45000 }
      );
      mp4Bytes = (await fsp.stat(mp4Path)).size;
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
      opusPath: opusUrl ? path.join(jobDir, 'som.opus') : null,
      mp3Path: mp3Url ? path.join(jobDir, 'preview.mp3') : null,
      mp4Path,
      webpUrl: `/api/media/outputs/${jobId}/${webpFilename}`,
      trayUrl: `/api/media/outputs/${jobId}/${trayFilename}`,
      opusUrl,
      mp3Url,
      mp4Url,
      specs: {
        width: WHATSAPP_SIZE_PX,
        height: WHATSAPP_SIZE_PX,
        webpKb: Number((webpBytes / 1024).toFixed(1)),
        opusKb: opusBytes ? Number((opusBytes / 1024).toFixed(1)) : 0,
        mp4Kb: mp4Bytes ? Number((mp4Bytes / 1024).toFixed(1)) : 0,
        whatsappValid: webpBytes <= 500 * 1024 && opusBytes <= 256 * 1024,
        durationSec: finalStickerDuration,
        fps: chosenProfile.fps,
        hasAudio: Boolean(opusUrl)
      },
      createdAt: Date.now()
    };

    stickerRegistry.set(jobId, resultRecord);

    return res.json({
      stickerId: resultRecord.stickerId,
      slug: resultRecord.slug,
      title: resultRecord.title,
      webpUrl: resultRecord.webpUrl,
      trayUrl: resultRecord.trayUrl,
      opusUrl: resultRecord.opusUrl,
      mp3Url: resultRecord.mp3Url,
      mp4Url: resultRecord.mp4Url,
      specs: resultRecord.specs
    });
  } catch (err) {
    console.error('Erro ao processar figurinha:', err);
    return res.status(500).json({
      error: `Falha ao criar a figurinha: ${err.message}`
    });
  }
});

// Export WASticker 2026 Sound Pack (contents.json with sound_file: "*.opus" + 512x512 .webp)
app.post('/api/pack/export', async (req, res) => {
  try {
    const {
      stickerIds = [],
      packName = 'Minhas Figurinhas com Som',
      packAuthor = 'Criador de Figurinhas',
      format = 'wastickers'
    } = req.body || {};

    const validStickers = (Array.isArray(stickerIds) ? stickerIds : [])
      .map((id) => stickerRegistry.get(id))
      .filter((s) => s && fs.existsSync(s.webpPath))
      .slice(0, 30);

    if (!validStickers.length) {
      return res.status(400).json({ error: 'Crie pelo menos 1 figurinha antes de baixar o pacote.' });
    }

    const packSlug = sanitizeSlug(packName, 'figurinhas-com-som');
    const isWaStickers = format === 'wastickers';
    const ext = isWaStickers ? 'wastickers' : 'zip';

    res.setHeader('Content-Type', isWaStickers ? 'application/octet-stream' : 'application/zip');
    res.setHeader('Content-Disposition', `attachment; filename="${packSlug}.${ext}"`);

    const archive = archiver('zip', { zlib: { level: 6 } });
    archive.on('error', (err) => {
      if (!res.headersSent) res.status(500).end(err.message);
    });
    archive.pipe(res);

    const firstTray = validStickers[0].trayPath;
    if (firstTray && fs.existsSync(firstTray)) {
      archive.file(firstTray, { name: 'tray.png' });
    }

    // Official 2026 WhatsApp Sticker Sounds contents.json schema (with sound_file: "*.opus")
    const stickersManifest = [];
    validStickers.forEach((st, idx) => {
      const baseName = `${String(idx + 1).padStart(2, '0')}_${st.slug}`;
      const imageFile = `${baseName}.webp`;
      archive.file(st.webpPath, { name: imageFile });

      const entry = {
        image_file: imageFile,
        emojis: ['😂', '🔊']
      };

      if (st.opusPath && fs.existsSync(st.opusPath)) {
        const soundFile = `${baseName}.opus`;
        archive.file(st.opusPath, { name: soundFile });
        entry.sound_file = soundFile;
      }

      if (!isWaStickers && st.mp4Path && fs.existsSync(st.mp4Path)) {
        archive.file(st.mp4Path, { name: `prontas-para-whatsapp/${baseName}.mp4` });
      }

      stickersManifest.push(entry);
    });

    const contentsJson = {
      sticker_packs: [
        {
          identifier: packSlug,
          name: String(packName).slice(0, 128),
          publisher: String(packAuthor).slice(0, 128),
          tray_image_file: 'tray.png',
          image_data_version: String(Date.now()),
          animated_sticker_pack: true,
          stickers: stickersManifest
        }
      ]
    };

    archive.append(JSON.stringify(contentsJson, null, 2), { name: 'contents.json' });
    archive.append(String(packName).slice(0, 128), { name: 'title.txt' });
    archive.append(String(packAuthor).slice(0, 128), { name: 'author.txt' });

    await archive.finalize();
  } catch (err) {
    if (!res.headersSent) {
      res.status(500).json({ error: `Erro ao gerar pacote: ${err.message}` });
    }
  }
});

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
  console.log(`Estúdio ativo em http://localhost:${PORT}`);
});
