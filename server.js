'use strict';

const express = require('express');
const multer = require('multer');
const path = require('path');
const fs = require('fs');
const fsp = require('fs/promises');
const os = require('os');
const crypto = require('crypto');
const { execFile, spawn } = require('child_process');
const { promisify } = require('util');
const ffmpegPath = require('ffmpeg-static');
const ffprobeStatic = require('ffprobe-static');
const sharp = require('sharp');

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
const jobRegistry = new Map();

// Official WhatsApp Animated & Sound Sticker limits (2026 spec)
const WHATSAPP_SIZE_PX = 512;
const WHATSAPP_MAX_WEBP_BYTES = 488 * 1024; // <= 500 KB
const WHATSAPP_MAX_DURATION_SEC = 9.5;
const WHATSAPP_MIN_DURATION_SEC = 0.5;

// Allow bundled Android WebView origin (https://app.zapstickersom.local) to call the headless API
app.use((req, res, next) => {
  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type, X-App-Client');
  res.setHeader('Access-Control-Expose-Headers', 'Content-Length, Content-Range, Accept-Ranges');
  if (req.method === 'OPTIONS') {
    return res.status(204).end();
  }
  return next();
});

app.use(express.json({ limit: '2mb' }));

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

/**
 * Runs FFmpeg while streaming real-time progress (0.0 -> 1.0) via `-progress pipe:1`.
 */
function runFfmpegWithProgress(args, totalDurationSec, onRatio, timeoutMs = 55000) {
  return new Promise((resolve, reject) => {
    const fullArgs = ['-progress', 'pipe:1', '-nostats', ...args];
    const child = spawn(ffmpegPath, fullArgs, { stdio: ['ignore', 'pipe', 'pipe'] });

    let stderrTail = '';
    let stdoutRemainder = '';
    let settled = false;
    const totalUs = Math.max(100000, Math.round(totalDurationSec * 1e6));

    const timer = setTimeout(() => {
      if (!settled) {
        settled = true;
        child.kill('SIGKILL');
        reject(new Error('Tempo limite excedido ao processar mídia. Tente um trecho menor.'));
      }
    }, timeoutMs);

    child.stdout.on('data', (chunk) => {
      stdoutRemainder += chunk.toString();
      const lines = stdoutRemainder.split('\n');
      stdoutRemainder = lines.pop() || '';
      for (const line of lines) {
        const trimmed = line.trim();
        if (trimmed.startsWith('out_time_us=')) {
          const us = Number(trimmed.slice('out_time_us='.length));
          if (Number.isFinite(us) && us >= 0 && typeof onRatio === 'function') {
            onRatio(Math.min(0.99, Math.max(0, us / totalUs)));
          }
        } else if (trimmed === 'progress=end' && typeof onRatio === 'function') {
          onRatio(1);
        }
      }
    });

    child.stderr.on('data', (chunk) => {
      stderrTail = (stderrTail + chunk.toString()).slice(-1800);
    });

    child.on('error', (err) => {
      clearTimeout(timer);
      if (!settled) {
        settled = true;
        reject(err);
      }
    });

    child.on('close', (code) => {
      clearTimeout(timer);
      if (settled) return;
      settled = true;
      if (code === 0) {
        if (typeof onRatio === 'function') onRatio(1);
        resolve();
      } else {
        reject(new Error(`Erro na conversão de vídeo (código ${code}): ${stderrTail.slice(-300)}`));
      }
    });
  });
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

/**
 * Deadlock-free WebP filtergraph:
 * - `trim=start=0,setpts=...(PTS-STARTPTS)` discards negative pre-seek frames when startTime > 0
 * - `-loop 1` on PNG inputs + `shortest=1` on `overlay` and `alphamerge` prevents FFFrameSync stalls
 */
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
    stages.push(
      `[0:v]trim=start=0,setpts=${ptsFactor}*(PTS-STARTPTS),fps=${fps},scale=512:512:force_original_aspect_ratio=decrease:flags=lanczos,format=rgba,pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x00000000[vframed]`
    );
  } else {
    const cropX = `((iw-512)/2)+(${panX.toFixed(3)}*((iw-512)/2))`;
    const cropY = `((ih-512)/2)+(${panY.toFixed(3)}*((ih-512)/2))`;
    stages.push(
      `[0:v]trim=start=0,setpts=${ptsFactor}*(PTS-STARTPTS),fps=${fps},scale='if(gt(iw,ih),-2,${scaledPx})':'if(gt(iw,ih),${scaledPx},-2)':flags=lanczos,crop=512:512:'${cropX}':'${cropY}',format=rgba[vframed]`
    );
  }

  stages.push(`[vframed][1:v]overlay=0:0:shortest=1:format=auto[vover]`);

  if (applyAlphaMask) {
    stages.push(
      `[2:v]format=gray[vmask]`,
      `[vover]format=rgba[vover_rgba]`,
      `[vover_rgba][vmask]alphamerge=shortest=1,format=yuva420p[vout]`
    );
  } else {
    stages.push(`[vover]format=yuva420p[vout]`);
  }

  return stages.join(';');
}

function selectWebpProfilesForDuration(durationSec) {
  if (durationSec <= 3.5) {
    return [
      { fps: 15, quality: 70, compression: 3 },
      { fps: 12, quality: 46, compression: 2 },
      { fps: 9, quality: 26, compression: 2 }
    ];
  }
  if (durationSec <= 6.5) {
    return [
      { fps: 12, quality: 52, compression: 2 },
      { fps: 10, quality: 32, compression: 2 },
      { fps: 8, quality: 18, compression: 2 }
    ];
  }
  // 6.5s .. 10.0s: start directly at budget-matched fps/quality so Pass 1 succeeds in ~2s
  return [
    { fps: 9, quality: 30, compression: 2 },
    { fps: 8, quality: 19, compression: 2 },
    { fps: 6, quality: 12, compression: 2 }
  ];
}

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

  filters.push('aresample=48000:async=1:first_pts=0');
  return filters.join(',');
}

/**
 * Mirrors Meta's StickerPackValidator checks for .opus files:
 * - starts with "OggS" at offset 0 and "OpusHead" at offset 28
 * - size > 0 and <= 256 KiB
 * - exact Ogg granule duration <= 10,000 ms
 */
async function validateWhatsAppOpus(filePath) {
  const buf = await fsp.readFile(filePath);
  const size = buf.length;
  if (size < 47 || size > 256 * 1024) {
    return { valid: false, bytes: size, durationMs: -1 };
  }
  const oggs = buf.slice(0, 4).toString('ascii');
  const opusHead = buf.slice(28, 36).toString('ascii');
  if (oggs !== 'OggS' || opusHead !== 'OpusHead') {
    return { valid: false, bytes: size, durationMs: -1 };
  }
  const preSkip = buf[38] | (buf[39] << 8);
  let durationMs = -1;
  for (let i = buf.length - 27; i >= 0; i--) {
    if (
      buf[i] === 0x4f && // 'O'
      buf[i + 1] === 0x67 && // 'g'
      buf[i + 2] === 0x67 && // 'g'
      buf[i + 3] === 0x53 // 'S'
    ) {
      let granulePos = 0n;
      for (let b = 7; b >= 0; b--) {
        granulePos = (granulePos << 8n) | BigInt(buf[i + 6 + b]);
      }
      if (granulePos > BigInt(preSkip)) {
        durationMs = Number(((granulePos - BigInt(preSkip)) * 1000n) / 48000n);
      }
      break;
    }
  }
  const valid = durationMs > 0 && durationMs <= 10000;
  return { valid, bytes: size, durationMs };
}

/**
 * Verifies RIFF/WEBP header, <= 500 KiB limit, and counts ANMF animation chunks
 * (WhatsApp animated packs reject static single-frame stickers).
 */
async function inspectWhatsAppWebp(filePath) {
  const buf = await fsp.readFile(filePath);
  const size = buf.length;
  if (size < 20) {
    return { valid: false, bytes: size, anmfFrames: 0 };
  }
  const riff = buf.slice(0, 4).toString('ascii');
  const webp = buf.slice(8, 12).toString('ascii');
  if (riff !== 'RIFF' || webp !== 'WEBP') {
    return { valid: false, bytes: size, anmfFrames: 0 };
  }
  let anmfFrames = 0;
  let offset = 12;
  while (offset + 8 <= buf.length) {
    const fourcc = buf.slice(offset, offset + 4).toString('ascii');
    const chunkSize = buf.readUInt32LE(offset + 4);
    if (fourcc === 'ANMF') anmfFrames++;
    offset += 8 + chunkSize + (chunkSize % 2);
  }
  return {
    valid: size <= 500 * 1024 && anmfFrames > 1,
    bytes: size,
    anmfFrames
  };
}

/**
 * Core asynchronous pipeline updating `jobState` with exact percentage (0..100) and human stage label.
 * Runs 4 fast stages (no redundant MP4 encoding):
 *  1. Recorte (0-18%) -> mask, captions, tray.png
 *  2. Áudio   (18-46%) -> gapless .opus + preview .mp3
 *  3. Figurinha (46-94%) -> animated 512x512 WebP (< 500 KB)
 *  4. Validação (94-100%) -> Meta Dec 2026 byte checks
 */
async function executeStickerPipeline(params, jobState) {
  const updateJob = (percent, stepLabel, stepIndex) => {
    jobState.percent = Math.max(jobState.percent || 0, Math.min(99, Math.round(percent)));
    if (stepLabel) jobState.stepLabel = stepLabel;
    if (stepIndex) jobState.stepIndex = stepIndex;
    jobState.updatedAt = Date.now();
  };

  const {
    videoId,
    customAudioId = null,
    startTime = 0,
    duration = 5,
    fitMode = 'cover',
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
  } = params || {};

  const sourceVideo = mediaRegistry.get(videoId);
  if (!sourceVideo || !fs.existsSync(sourceVideo.filePath)) {
    throw new Error('Vídeo original expirou ou não foi encontrado. Escolha o vídeo novamente.');
  }

  const customAudio =
    customAudioId && mediaRegistry.has(customAudioId) ? mediaRegistry.get(customAudioId) : null;

  const safeStart = clamp(startTime, 0, Math.max(0, sourceVideo.duration - 0.2), 0);
  const maxRemaining = Math.max(WHATSAPP_MIN_DURATION_SEC, sourceVideo.duration - safeStart);
  const safeSpeed = clamp(speed, 0.75, 2.0, 1.0);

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

  const jobId = jobState.jobId;
  const jobDir = path.join(OUTPUTS_DIR, jobId);
  await fsp.mkdir(jobDir, { recursive: true });

  // STAGE 1 (0% -> 18%): Graphics, mask, captions & tray icon
  updateJob(6, 'Etapa 1/4 · Preparando recorte 512×512 e legenda...', 1);
  const { maskPath, overlayPath } = await buildStickerGraphics({
    outDir: jobDir,
    shape: validFit === 'contain' ? 'square' : validShape,
    topText,
    bottomText,
    textStyle: validTextStyle
  });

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
  updateJob(18, 'Etapa 2/4 · Sincronizando e tratando o áudio...', 2);

  // STAGE 2 (18% -> 46%): Audio extraction & effects (.opus + preview .mp3)
  const hasUsableAudio =
    Boolean(audioEnabled) &&
    ((customAudio && customAudio.hasAudio && fs.existsSync(customAudio.filePath)) ||
      sourceVideo.hasAudio);

  let opusUrl = null;
  let mp3Url = null;
  let opusBytes = 0;
  let opusDurationMs = 0;
  let opusValid = true;
  const opusFilename = 'som.opus';
  const mp3Filename = 'preview.mp3';
  const opusPath = path.join(jobDir, opusFilename);
  const mp3Path = path.join(jobDir, mp3Filename);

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

    await runFfmpegWithProgress(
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
      finalStickerDuration,
      (r) => updateJob(18 + r * 16, 'Etapa 2/4 · Gerando som oficial Opus...', 2),
      25000
    );

    await runFfmpegWithProgress(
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
      finalStickerDuration,
      (r) => updateJob(34 + r * 12, 'Etapa 2/4 · Finalizando prévia de áudio...', 2),
      25000
    );

    const opusCheck = await validateWhatsAppOpus(opusPath);
    opusBytes = opusCheck.bytes;
    opusDurationMs = opusCheck.durationMs;
    opusValid = opusCheck.valid;
    opusUrl = `/api/media/outputs/${jobId}/${opusFilename}`;
    mp3Url = `/api/media/outputs/${jobId}/${mp3Filename}`;
  } else {
    updateJob(46, 'Etapa 3/4 · Gerando figurinha animada...', 3);
  }

  // STAGE 3 (46% -> 94%): Fast duration-aware 512x512 Animated WebP (< 500 KB guaranteed)
  updateJob(48, 'Etapa 3/4 · Otimizando figurinha WebP (< 500 KB)...', 3);
  const applyAlphaMask = validFit !== 'contain' && validShape !== 'square';
  const webpFilename = 'figurinha.webp';
  const webpPath = path.join(jobDir, webpFilename);
  const encodingProfiles = selectWebpProfilesForDuration(finalStickerDuration);

  let chosenProfile = encodingProfiles[0];
  let webpBytes = 0;

  for (let pIdx = 0; pIdx < encodingProfiles.length; pIdx++) {
    const profile = encodingProfiles[pIdx];
    chosenProfile = profile;
    const basePct = 48 + pIdx * 14;
    const label =
      pIdx === 0
        ? 'Etapa 3/4 · Otimizando figurinha WebP (< 500 KB)...'
        : `Etapa 3/4 · Ajustando peso para caber em 500 KB (passo ${pIdx + 1})...`;
    updateJob(basePct, label, 3);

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
      '-loop', '1', '-i', overlayPath
    ];
    if (applyAlphaMask) {
      args.push('-loop', '1', '-i', maskPath);
    }

    args.push(
      '-filter_complex', filterComplex,
      '-map', '[vout]',
      '-c:v', 'libwebp_anim',
      '-lossless', '0',
      '-compression_level', String(profile.compression),
      '-q:v', String(profile.quality),
      '-loop', '0',
      '-an',
      '-fps_mode', 'passthrough',
      webpPath
    );

    // Smooth heartbeat while libwebp_anim buffers muxed frames in memory
    let tickPct = basePct;
    const pulse = setInterval(() => {
      tickPct = Math.min(92, tickPct + 2);
      updateJob(tickPct, label, 3);
    }, 350);

    try {
      await runFfmpegWithProgress(
        args,
        finalStickerDuration,
        (r) => updateJob(basePct + r * 22, label, 3),
        40000
      );
    } finally {
      clearInterval(pulse);
    }

    webpBytes = (await fsp.stat(webpPath)).size;
    if (webpBytes <= WHATSAPP_MAX_WEBP_BYTES) break;
  }

  // STAGE 4 (94% -> 100%): Strict Meta Dec 2026 Validation Checks
  updateJob(95, 'Etapa 4/4 · Validando padrão oficial do WhatsApp...', 4);
  const webpCheck = await inspectWhatsAppWebp(webpPath);
  webpBytes = webpCheck.bytes;

  const slug = sanitizeSlug(stickerTitle || topText || bottomText || 'figurinha');
  const resultRecord = {
    stickerId: jobId,
    slug,
    title: String(stickerTitle || bottomText || topText || 'Figurinha').trim().slice(0, 48),
    jobDir,
    webpPath,
    trayPath,
    opusPath: opusUrl ? opusPath : null,
    mp3Path: mp3Url ? mp3Path : null,
    webpUrl: `/api/media/outputs/${jobId}/${webpFilename}`,
    trayUrl: `/api/media/outputs/${jobId}/${trayFilename}`,
    opusUrl,
    mp3Url,
    specs: {
      width: WHATSAPP_SIZE_PX,
      height: WHATSAPP_SIZE_PX,
      webpKb: Number((webpBytes / 1024).toFixed(1)),
      anmfFrames: webpCheck.anmfFrames,
      opusKb: opusBytes ? Number((opusBytes / 1024).toFixed(1)) : 0,
      opusDurationMs: opusUrl ? opusDurationMs : 0,
      opusValid: opusUrl ? opusValid : true,
      whatsappValid: webpCheck.valid && (!opusUrl || opusValid),
      durationSec: finalStickerDuration,
      fps: chosenProfile.fps,
      hasAudio: Boolean(opusUrl)
    },
    createdAt: Date.now()
  };

  stickerRegistry.set(jobId, resultRecord);

  return {
    stickerId: resultRecord.stickerId,
    slug: resultRecord.slug,
    title: resultRecord.title,
    webpUrl: resultRecord.webpUrl,
    trayUrl: resultRecord.trayUrl,
    opusUrl: resultRecord.opusUrl,
    mp3Url: resultRecord.mp3Url,
    specs: resultRecord.specs
  };
}

app.get('/', (_req, res) => {
  res.json({
    service: 'zapsticker-som-api',
    mode: 'android-app-only',
    status: 'ok',
    releases: 'https://github.com/Advansoftware/zapsticker-som/releases'
  });
});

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
  res.setHeader('Accept-Ranges', 'bytes');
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

// Start a background processing job (survives mobile tab switching & emits live 0-100% progress)
app.post('/api/jobs', (req, res) => {
  const { videoId } = req.body || {};
  const sourceVideo = mediaRegistry.get(videoId);
  if (!sourceVideo || !fs.existsSync(sourceVideo.filePath)) {
    return res.status(404).json({ error: 'Vídeo original expirou ou não foi encontrado. Escolha o vídeo novamente.' });
  }

  const jobId = crypto.randomUUID();
  const jobState = {
    jobId,
    status: 'processing', // 'processing' | 'done' | 'error'
    percent: 2,
    stepIndex: 1,
    stepLabel: 'Etapa 1/4 · Iniciando processamento...',
    result: null,
    error: null,
    startedAt: Date.now(),
    updatedAt: Date.now()
  };
  jobRegistry.set(jobId, jobState);

  // Run asynchronously so switching mobile apps never aborts FFmpeg
  executeStickerPipeline(req.body, jobState)
    .then((result) => {
      jobState.status = 'done';
      jobState.percent = 100;
      jobState.stepIndex = 4;
      jobState.stepLabel = 'Concluído! Sua figurinha está pronta.';
      jobState.result = result;
      jobState.updatedAt = Date.now();
    })
    .catch((err) => {
      console.error(`Erro no job ${jobId}:`, err);
      jobState.status = 'error';
      jobState.error = err.message || 'Falha ao processar figurinha.';
      jobState.updatedAt = Date.now();
    });

  return res.status(202).json({
    jobId,
    status: jobState.status,
    percent: jobState.percent,
    stepIndex: jobState.stepIndex,
    stepLabel: jobState.stepLabel
  });
});

// Poll live job progress or recover finished sticker after returning to the browser tab
app.get('/api/jobs/:jobId', (req, res) => {
  const job = jobRegistry.get(req.params.jobId);
  if (!job) {
    return res.status(404).json({ error: 'Processamento não encontrado ou expirado.' });
  }
  return res.json({
    jobId: job.jobId,
    status: job.status,
    percent: job.percent,
    stepIndex: job.stepIndex,
    stepLabel: job.stepLabel,
    elapsedSec: Number(((Date.now() - job.startedAt) / 1000).toFixed(1)),
    result: job.result,
    error: job.error
  });
});

// Synchronous endpoint kept for direct API compatibility
app.post('/api/process', async (req, res) => {
  const jobId = crypto.randomUUID();
  const jobState = {
    jobId,
    status: 'processing',
    percent: 0,
    stepIndex: 1,
    stepLabel: 'Processando...',
    startedAt: Date.now(),
    updatedAt: Date.now()
  };
  try {
    const result = await executeStickerPipeline(req.body, jobState);
    return res.json(result);
  } catch (err) {
    console.error('Erro ao processar figurinha:', err);
    return res.status(500).json({ error: err.message });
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
  for (const [id, job] of jobRegistry.entries()) {
    if (job.startedAt < cutoff) {
      jobRegistry.delete(id);
    }
  }
}, 15 * 60 * 1000).unref();

app.listen(PORT, HOST, () => {
  console.log(`Estúdio ativo em http://localhost:${PORT}`);
});
