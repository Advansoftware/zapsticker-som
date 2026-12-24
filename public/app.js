'use strict';

(() => {
  // Light-dismiss fallback for <dialog closedby="any">
  if (typeof HTMLDialogElement !== 'undefined' && !('closedBy' in HTMLDialogElement.prototype)) {
    const isOutside = (e, dialog) => {
      const r = dialog.getBoundingClientRect();
      return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
    };
    for (const dialog of document.querySelectorAll('dialog[closedby="any"]')) {
      let downOutside = false;
      dialog.addEventListener('pointerdown', (e) => {
        downOutside = isOutside(e, dialog);
      });
      dialog.addEventListener('pointerup', (e) => {
        if (downOutside && isOutside(e, dialog)) dialog.close();
      });
    }
  }

  const MAX_CLIP_SEC = 10.0;
  const MIN_CLIP_SEC = 0.8;

  const state = {
    video: null, // { mediaId, mediaUrl, duration, width, height, hasAudio, originalName }
    customAudio: null,
    fitMode: 'cover', // 'cover' | 'contain'
    zoom: 1,
    panX: 0, // -1 .. 1
    panY: 0, // -1 .. 1
    speed: 1,
    startTime: 0,
    endTime: 5,
    audioEnabled: true,
    currentResult: null,
    packStickers: [],
    micRecorder: null,
    micChunks: []
  };

  const el = {
    announcer: document.getElementById('live-announcer'),
    pageHeading: document.getElementById('page-heading'),
    btnTopClose: document.getElementById('btn-top-close'),
    topbarSpacer: document.getElementById('topbar-spacer'),
    btnOpenPack: document.getElementById('btn-open-pack'),
    packCountBadge: document.getElementById('pack-count-badge'),

    errorBanner: document.getElementById('error-banner'),
    errorText: document.getElementById('error-banner-text'),
    btnDismissError: document.getElementById('btn-dismiss-error'),

    viewUpload: document.getElementById('view-upload'),
    viewEditor: document.getElementById('view-editor'),
    viewResult: document.getElementById('view-result'),

    inputVideoFile: document.getElementById('input-video-file'),
    inputCameraFile: document.getElementById('input-camera-file'),
    btnLoadDemo: document.getElementById('btn-load-demo'),
    uploadProgressWrap: document.getElementById('upload-progress-wrap'),
    uploadProgressBar: document.getElementById('upload-progress-bar'),
    uploadProgressLabel: document.getElementById('upload-progress-label'),
    uploadProgressPct: document.getElementById('upload-progress-pct'),

    editorForm: document.getElementById('editor-form'),
    stickerStage: document.getElementById('sticker-stage'),
    editorVideo: document.getElementById('editor-video'),
    previewBottomText: document.getElementById('preview-bottom-text'),
    btnStageSound: document.getElementById('btn-stage-sound'),
    stageSoundIcon: document.getElementById('stage-sound-icon'),
    stageSoundText: document.getElementById('stage-sound-text'),
    gestureHintPill: document.getElementById('gesture-hint-pill'),

    zoomRow: document.getElementById('zoom-row'),
    rangeZoom: document.getElementById('range-zoom'),
    btnPreviewSlice: document.getElementById('btn-preview-slice'),
    previewSliceIcon: document.getElementById('preview-slice-icon'),
    previewSliceLabel: document.getElementById('preview-slice-label'),

    timelineTrack: document.getElementById('timeline-track'),
    trimPlayhead: document.getElementById('trim-playhead'),
    trimWindow: document.getElementById('trim-window'),
    trimHandleLeft: document.getElementById('trim-handle-left'),
    trimHandleRight: document.getElementById('trim-handle-right'),
    trimBody: document.getElementById('trim-body'),
    trimTimeLabel: document.getElementById('trim-time-label'),

    inputBottomText: document.getElementById('input-bottom-text'),
    btnRecordMic: document.getElementById('btn-record-mic'),
    micBtnLabel: document.getElementById('mic-btn-label'),
    inputCustomAudio: document.getElementById('input-custom-audio'),
    btnClearAudio: document.getElementById('btn-clear-audio'),
    customAudioStatus: document.getElementById('custom-audio-status'),

    processProgressWrap: document.getElementById('process-progress-wrap'),
    btnSubmitSlice: document.getElementById('btn-submit-slice'),
    btnCancelEditor: document.getElementById('btn-cancel-editor'),

    btnPlayUnifiedSticker: document.getElementById('btn-play-unified-sticker'),
    resultWebpImg: document.getElementById('result-webp-img'),
    unifiedSoundBadge: document.getElementById('unified-sound-badge'),
    unifiedSpeakerIcon: document.getElementById('unified-speaker-icon'),
    unifiedSpeakerText: document.getElementById('unified-speaker-text'),
    resultAudioEl: document.getElementById('result-audio-el'),
    resultMetaPill: document.getElementById('result-meta-pill'),

    btnDownloadForWa: document.getElementById('btn-download-for-wa'),
    btnShareSingle: document.getElementById('btn-share-single'),
    btnBackToEdit: document.getElementById('btn-back-to-edit'),
    btnNewVideo: document.getElementById('btn-new-video'),

    packDialog: document.getElementById('pack-dialog'),
    inputPackName: document.getElementById('input-pack-name'),
    packEmptyMsg: document.getElementById('pack-empty-msg'),
    packList: document.getElementById('pack-list'),
    btnExportWastickers: document.getElementById('btn-export-wastickers'),
    btnExportZip: document.getElementById('btn-export-zip')
  };

  function clamp(v, min, max) {
    return Math.min(max, Math.max(min, v));
  }

  function announce(text) {
    if (el.announcer) el.announcer.textContent = text;
  }

  function showError(msg) {
    el.errorText.textContent = msg;
    el.errorBanner.hidden = false;
  }

  function clearError() {
    el.errorBanner.hidden = true;
    el.errorText.textContent = '';
  }

  el.btnDismissError.addEventListener('click', clearError);

  el.packDialog.addEventListener('close', () => {
    el.packDialog.returnValue = '';
  });

  function switchView(viewName) {
    clearError();
    el.viewUpload.hidden = viewName !== 'upload';
    el.viewEditor.hidden = viewName !== 'editor';
    el.viewResult.hidden = viewName !== 'result';

    const showClose = viewName !== 'upload';
    el.btnTopClose.hidden = !showClose;
    el.topbarSpacer.hidden = showClose;

    if (viewName === 'result') {
      el.pageHeading.textContent = 'Figurinha pronta';
      el.editorVideo.pause();
    } else {
      el.pageHeading.textContent = 'Criar figurinha';
      el.resultAudioEl.pause();
    }
  }

  el.btnTopClose.addEventListener('click', () => {
    el.editorVideo.pause();
    el.resultAudioEl.pause();
    switchView('upload');
  });

  el.btnCancelEditor.addEventListener('click', () => {
    el.editorVideo.pause();
    switchView('upload');
  });

  el.btnNewVideo.addEventListener('click', () => {
    el.resultAudioEl.pause();
    switchView('upload');
  });

  el.btnBackToEdit.addEventListener('click', () => {
    el.resultAudioEl.pause();
    switchView('editor');
    playPreviewSlice();
  });

  // Upload Media Helper
  function uploadMediaFile(file, kind = 'video') {
    return new Promise((resolve, reject) => {
      const formData = new FormData();
      formData.append('media', file);
      formData.append('kind', kind);

      const xhr = new XMLHttpRequest();
      xhr.open('POST', '/api/upload');

      if (kind === 'video') {
        el.uploadProgressWrap.hidden = false;
        el.uploadProgressLabel.textContent = 'Carregando seu vídeo...';
        el.uploadProgressBar.value = 0;
        el.uploadProgressPct.textContent = '0%';
      }

      xhr.upload.addEventListener('progress', (e) => {
        if (kind === 'video' && e.lengthComputable) {
          const pct = Math.round((e.loaded / e.total) * 100);
          el.uploadProgressBar.value = pct;
          el.uploadProgressPct.textContent = `${pct}%`;
        }
      });

      xhr.addEventListener('load', () => {
        el.uploadProgressWrap.hidden = true;
        try {
          const data = JSON.parse(xhr.responseText || '{}');
          if (xhr.status >= 200 && xhr.status < 300) resolve(data);
          else reject(new Error(data.error || 'Erro ao carregar arquivo.'));
        } catch (_e) {
          reject(new Error('Falha ao interpretar resposta do servidor.'));
        }
      });

      xhr.addEventListener('error', () => {
        el.uploadProgressWrap.hidden = true;
        reject(new Error('Falha de rede ao enviar o arquivo.'));
      });

      xhr.send(formData);
    });
  }

  async function onPickVideo(file) {
    if (!file) return;
    clearError();
    try {
      const info = await uploadMediaFile(file, 'video');
      openVideoInEditor(info);
    } catch (err) {
      showError(err.message);
    }
  }

  el.inputVideoFile.addEventListener('change', (e) => {
    const f = e.target.files && e.target.files[0];
    onPickVideo(f);
    e.target.value = '';
  });

  el.inputCameraFile.addEventListener('change', (e) => {
    const f = e.target.files && e.target.files[0];
    onPickVideo(f);
    e.target.value = '';
  });

  el.btnLoadDemo.addEventListener('click', async () => {
    clearError();
    el.btnLoadDemo.disabled = true;
    el.uploadProgressWrap.hidden = false;
    el.uploadProgressLabel.textContent = 'Abrindo vídeo exemplo...';
    el.uploadProgressBar.removeAttribute('value');
    el.uploadProgressPct.textContent = '';

    try {
      const resp = await fetch('/api/demo-video', { method: 'POST' });
      const data = await resp.json();
      if (!resp.ok) throw new Error(data.error || 'Erro ao abrir exemplo.');
      openVideoInEditor(data);
    } catch (err) {
      showError(err.message);
    } finally {
      el.btnLoadDemo.disabled = false;
      el.uploadProgressWrap.hidden = true;
    }
  });

  function getMaxSourceSlice() {
    // Allow up to 10s final duration (scaled by playback speed)
    return Math.min(
      state.video ? state.video.duration : MAX_CLIP_SEC,
      Number((MAX_CLIP_SEC * state.speed).toFixed(2))
    );
  }

  function openVideoInEditor(videoInfo) {
    state.video = videoInfo;
    state.customAudio = null;
    state.fitMode = 'cover';
    state.zoom = 1;
    state.panX = 0;
    state.panY = 0;
    state.speed = 1;
    state.startTime = 0;
    state.endTime = Math.min(videoInfo.duration, MAX_CLIP_SEC);
    state.audioEnabled = true;

    // Reset radio & input controls
    const coverRadio = document.querySelector('input[name="fitMode"][value="cover"]');
    if (coverRadio) coverRadio.checked = true;
    const speed1Radio = document.querySelector('input[name="speed"][value="1"]');
    if (speed1Radio) speed1Radio.checked = true;
    const voiceNorm = document.querySelector('input[name="voiceEffect"][value="normal"]');
    if (voiceNorm) voiceNorm.checked = true;

    el.rangeZoom.value = '1';
    el.inputBottomText.value = '';
    el.previewBottomText.textContent = '';
    el.btnClearAudio.hidden = true;
    el.customAudioStatus.hidden = true;

    updateSoundPillUI();
    el.editorVideo.src = videoInfo.mediaUrl;
    el.editorVideo.playbackRate = 1;
    el.editorVideo.muted = !state.audioEnabled;

    switchView('editor');
    updateStageTransform();
    renderTrimmerUI();

    el.editorVideo.currentTime = 0;
    el.editorVideo.play().then(() => {
      setPreviewButtonPlaying(true);
    }).catch(() => {
      // Mobile browser blocked unmuted autoplay before direct tap on "Ver o trecho"
      setPreviewButtonPlaying(false);
    });
  }

  function updateSoundPillUI() {
    el.btnStageSound.setAttribute('aria-pressed', String(state.audioEnabled));
    el.stageSoundIcon.textContent = state.audioEnabled ? '🔊' : '🔇';
    el.stageSoundText.textContent = state.audioEnabled ? 'Com som' : 'Sem som';
    el.editorVideo.muted = !state.audioEnabled;
  }

  el.btnStageSound.addEventListener('click', () => {
    state.audioEnabled = !state.audioEnabled;
    updateSoundPillUI();
  });

  function setPreviewButtonPlaying(isPlaying) {
    el.previewSliceIcon.textContent = isPlaying ? '❚❚' : '▶';
    el.previewSliceLabel.textContent = isPlaying ? 'Pausar trecho' : 'Ver o trecho';
  }

  function playPreviewSlice() {
    if (!state.video) return;
    el.editorVideo.muted = !state.audioEnabled;
    el.editorVideo.playbackRate = state.speed;
    el.editorVideo.currentTime = state.startTime;
    el.editorVideo.play().then(() => {
      setPreviewButtonPlaying(true);
    }).catch(() => {
      setPreviewButtonPlaying(false);
    });
  }

  el.btnPreviewSlice.addEventListener('click', () => {
    if (!state.video) return;
    if (el.editorVideo.paused) {
      playPreviewSlice();
    } else {
      el.editorVideo.pause();
      setPreviewButtonPlaying(false);
    }
  });

  // Loop strictly within [startTime, endTime] and move playhead
  el.editorVideo.addEventListener('timeupdate', () => {
    if (!state.video) return;
    const total = Math.max(0.1, state.video.duration);
    const cur = el.editorVideo.currentTime;

    if (cur >= state.endTime || cur < state.startTime - 0.15) {
      el.editorVideo.currentTime = state.startTime;
      if (!el.editorVideo.paused) {
        el.editorVideo.play().catch(() => {});
      }
    }

    const pct = clamp((el.editorVideo.currentTime / total) * 100, 0, 100);
    el.trimPlayhead.style.insetInlineStart = `${pct.toFixed(2)}%`;
  });

  el.editorVideo.addEventListener('pause', () => setPreviewButtonPlaying(false));
  el.editorVideo.addEventListener('play', () => setPreviewButtonPlaying(true));

  // Update 1:1 Stage Crop / Contain & Pinch-Drag Math
  function updateStageTransform() {
    const isCover = state.fitMode === 'cover';
    el.stickerStage.classList.toggle('is-cover', isCover);
    el.stickerStage.classList.toggle('is-contain', !isCover);
    el.zoomRow.hidden = !isCover;
    el.gestureHintPill.hidden = !isCover;

    if (isCover && state.video) {
      const vw = state.video.width || 512;
      const vh = state.video.height || 512;
      const aspect = vw / vh;
      const scaledShort = 512 * state.zoom;
      const scaledW = aspect >= 1 ? scaledShort * aspect : scaledShort;
      const scaledH = aspect >= 1 ? scaledShort : scaledShort / aspect;
      const maxShiftPctX = Math.max(0, ((scaledW - 512) / 2 / 512) * 100);
      const maxShiftPctY = Math.max(0, ((scaledH - 512) / 2 / 512) * 100);

      const tx = (-state.panX * maxShiftPctX).toFixed(2);
      const ty = (-state.panY * maxShiftPctY).toFixed(2);
      el.editorVideo.style.transform = `translate(${tx}%, ${ty}%) scale(${state.zoom})`;
    } else {
      el.editorVideo.style.transform = 'none';
    }
  }

  // MULTI-TOUCH PINCH-TO-ZOOM + 1-FINGER DRAG ON #sticker-stage
  const activePointers = new Map();
  let gestureBase = null;

  function getPointersArray() {
    return Array.from(activePointers.values());
  }

  function initGestureSnapshot() {
    const pts = getPointersArray();
    const boxSize = el.stickerStage.clientWidth || 300;
    if (pts.length === 1) {
      gestureBase = {
        mode: 'pan',
        startX: pts[0].x,
        startY: pts[0].y,
        panX: state.panX,
        panY: state.panY,
        boxSize
      };
    } else if (pts.length >= 2) {
      const dx = pts[1].x - pts[0].x;
      const dy = pts[1].y - pts[0].y;
      gestureBase = {
        mode: 'pinch',
        dist: Math.max(20, Math.hypot(dx, dy)),
        midX: (pts[0].x + pts[1].x) / 2,
        midY: (pts[0].y + pts[1].y) / 2,
        zoom: state.zoom,
        panX: state.panX,
        panY: state.panY,
        boxSize
      };
    } else {
      gestureBase = null;
    }
  }

  el.stickerStage.addEventListener('pointerdown', (e) => {
    if (state.fitMode !== 'cover' || e.target.closest('button')) return;
    el.stickerStage.setPointerCapture(e.pointerId);
    activePointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    el.gestureHintPill.style.opacity = '0.25';
    initGestureSnapshot();
  });

  el.stickerStage.addEventListener('pointermove', (e) => {
    if (!activePointers.has(e.pointerId) || !gestureBase) return;
    activePointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    const pts = getPointersArray();

    if (pts.length === 1 && gestureBase.mode === 'pan') {
      const dx = (pts[0].x - gestureBase.startX) / (gestureBase.boxSize * 0.44);
      const dy = (pts[0].y - gestureBase.startY) / (gestureBase.boxSize * 0.44);
      state.panX = clamp(gestureBase.panX - dx, -1, 1);
      state.panY = clamp(gestureBase.panY - dy, -1, 1);
      updateStageTransform();
    } else if (pts.length >= 2 && gestureBase.mode === 'pinch') {
      const dist = Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y);
      const scaleRatio = dist / gestureBase.dist;
      state.zoom = clamp(Number((gestureBase.zoom * scaleRatio).toFixed(2)), 1, 3);
      el.rangeZoom.value = String(state.zoom);

      const midX = (pts[0].x + pts[1].x) / 2;
      const midY = (pts[0].y + pts[1].y) / 2;
      const dx = (midX - gestureBase.midX) / (gestureBase.boxSize * 0.44);
      const dy = (midY - gestureBase.midY) / (gestureBase.boxSize * 0.44);
      state.panX = clamp(gestureBase.panX - dx, -1, 1);
      state.panY = clamp(gestureBase.panY - dy, -1, 1);
      updateStageTransform();
    }
  });

  ['pointerup', 'pointercancel'].forEach((evt) => {
    el.stickerStage.addEventListener(evt, (e) => {
      activePointers.delete(e.pointerId);
      if (activePointers.size === 0) {
        el.gestureHintPill.style.opacity = '1';
      }
      initGestureSnapshot();
    });
  });

  // Framing Mode & Zoom Slider & Speed Radios
  document.querySelectorAll('input[name="fitMode"]').forEach((r) => {
    r.addEventListener('change', () => {
      state.fitMode = r.value;
      updateStageTransform();
    });
  });

  el.rangeZoom.addEventListener('input', () => {
    state.zoom = Number(el.rangeZoom.value) || 1;
    updateStageTransform();
  });

  document.querySelectorAll('input[name="speed"]').forEach((r) => {
    r.addEventListener('change', () => {
      state.speed = Number(r.value) || 1;
      el.editorVideo.playbackRate = state.speed;
      // Ensure selected clip still fits <= 10s output duration
      const maxSlice = getMaxSourceSlice();
      if (state.endTime - state.startTime > maxSlice) {
        state.endTime = Math.min(state.video ? state.video.duration : 5, state.startTime + maxSlice);
      }
      renderTrimmerUI();
    });
  });

  // INTERACTIVE VISUAL GREEN TIMELINE TRIMMER BAR
  function formatClock(sec) {
    const s = Math.max(0, Math.round(sec));
    const mins = Math.floor(s / 60);
    const rem = String(s % 60).padStart(2, '0');
    return `${mins}:${rem}`;
  }

  function renderTrimmerUI() {
    if (!state.video) return;
    const total = Math.max(0.2, state.video.duration);
    const leftPct = clamp((state.startTime / total) * 100, 0, 98);
    const widthPct = clamp(((state.endTime - state.startTime) / total) * 100, 4, 100 - leftPct);

    el.trimWindow.style.insetInlineStart = `${leftPct.toFixed(2)}%`;
    el.trimWindow.style.inlineSize = `${widthPct.toFixed(2)}%`;

    const outSec = (state.endTime - state.startTime) / state.speed;
    const durFormatted = outSec >= 9.95 ? '10 s' : `${outSec.toFixed(1).replace('.0', '').replace('.', ',')} s`;
    el.trimTimeLabel.textContent = `${formatClock(state.startTime)} a ${formatClock(state.endTime)} · ${durFormatted}`;
  }

  let trimDrag = null;

  function beginTrimDrag(e, role) {
    if (!state.video) return;
    e.stopPropagation();
    const target = e.currentTarget;
    target.setPointerCapture(e.pointerId);
    trimDrag = {
      role, // 'left' | 'right' | 'move'
      startX: e.clientX,
      trackWidth: el.timelineTrack.clientWidth || 300,
      initialStart: state.startTime,
      initialEnd: state.endTime
    };
  }

  function onTrimMove(e) {
    if (!trimDrag || !state.video) return;
    const total = state.video.duration;
    const maxSpan = getMaxSourceSlice();
    const minSpan = Math.min(MIN_CLIP_SEC, total);
    const deltaSec = ((e.clientX - trimDrag.startX) / trimDrag.trackWidth) * total;

    if (trimDrag.role === 'move') {
      const span = trimDrag.initialEnd - trimDrag.initialStart;
      const nextStart = clamp(trimDrag.initialStart + deltaSec, 0, Math.max(0, total - span));
      state.startTime = Number(nextStart.toFixed(2));
      state.endTime = Number((nextStart + span).toFixed(2));
      el.editorVideo.currentTime = state.startTime;
    } else if (trimDrag.role === 'left') {
      const minAllowed = Math.max(0, trimDrag.initialEnd - maxSpan);
      const maxAllowed = Math.max(0, trimDrag.initialEnd - minSpan);
      state.startTime = Number(clamp(trimDrag.initialStart + deltaSec, minAllowed, maxAllowed).toFixed(2));
      el.editorVideo.currentTime = state.startTime;
    } else if (trimDrag.role === 'right') {
      const minAllowed = Math.min(total, trimDrag.initialStart + minSpan);
      const maxAllowed = Math.min(total, trimDrag.initialStart + maxSpan);
      state.endTime = Number(clamp(trimDrag.initialEnd + deltaSec, minAllowed, maxAllowed).toFixed(2));
    }

    renderTrimmerUI();
  }

  function endTrimDrag() {
    if (!trimDrag) return;
    trimDrag = null;
    playPreviewSlice();
  }

  el.trimBody.addEventListener('pointerdown', (e) => beginTrimDrag(e, 'move'));
  el.trimHandleLeft.addEventListener('pointerdown', (e) => beginTrimDrag(e, 'left'));
  el.trimHandleRight.addEventListener('pointerdown', (e) => beginTrimDrag(e, 'right'));

  [el.trimBody, el.trimHandleLeft, el.trimHandleRight].forEach((node) => {
    node.addEventListener('pointermove', onTrimMove);
    node.addEventListener('pointerup', endTrimDrag);
    node.addEventListener('pointercancel', endTrimDrag);
  });

  // Live Caption & Optional Voice Recording
  el.inputBottomText.addEventListener('input', () => {
    el.previewBottomText.textContent = el.inputBottomText.value.trim();
  });

  el.inputCustomAudio.addEventListener('change', async (e) => {
    const file = e.target.files && e.target.files[0];
    e.target.value = '';
    if (!file) return;
    clearError();
    try {
      const uploaded = await uploadMediaFile(file, 'audio');
      state.customAudio = uploaded;
      el.customAudioStatus.textContent = `Áudio aplicado: ${uploaded.originalName}`;
      el.customAudioStatus.hidden = false;
      el.btnClearAudio.hidden = false;
    } catch (err) {
      showError(err.message);
    }
  });

  el.btnClearAudio.addEventListener('click', () => {
    state.customAudio = null;
    el.customAudioStatus.hidden = true;
    el.btnClearAudio.hidden = true;
  });

  el.btnRecordMic.addEventListener('click', async () => {
    clearError();
    if (state.micRecorder && state.micRecorder.state === 'recording') {
      state.micRecorder.stop();
      return;
    }
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      showError('Microfone indisponível neste navegador. Use "Trocar áudio".');
      return;
    }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      state.micChunks = [];
      const rec = new MediaRecorder(stream);
      state.micRecorder = rec;

      rec.addEventListener('dataavailable', (ev) => {
        if (ev.data && ev.data.size > 0) state.micChunks.push(ev.data);
      });

      rec.addEventListener('stop', async () => {
        stream.getTracks().forEach((t) => t.stop());
        el.btnRecordMic.classList.remove('is-recording');
        el.micBtnLabel.textContent = '🎙️ Gravar voz por cima';

        if (!state.micChunks.length) return;
        const blob = new Blob(state.micChunks, { type: rec.mimeType || 'audio/webm' });
        const ext = blob.type.includes('mp4') ? '.m4a' : blob.type.includes('ogg') ? '.ogg' : '.webm';
        const file = new File([blob], `voz-figurinha${ext}`, { type: blob.type });
        try {
          const uploaded = await uploadMediaFile(file, 'audio');
          state.customAudio = uploaded;
          el.customAudioStatus.textContent = 'Sua gravação de voz será usada na figurinha!';
          el.customAudioStatus.hidden = false;
          el.btnClearAudio.hidden = false;
        } catch (err) {
          showError(err.message);
        }
      });

      rec.start();
      el.btnRecordMic.classList.add('is-recording');
      el.micBtnLabel.textContent = '⏹ Parar gravação';
    } catch (_err) {
      showError('Permita o acesso ao microfone no navegador para gravar sua voz.');
    }
  });

  // SUBMIT ("Usar esse trecho") -> CREATE UNIFIED SOUND STICKER
  el.editorForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (!state.video) return;
    clearError();

    el.editorVideo.pause();
    el.btnSubmitSlice.disabled = true;
    el.processProgressWrap.hidden = false;

    const voiceFx = (document.querySelector('input[name="voiceEffect"]:checked') || {}).value || 'normal';

    const payload = {
      videoId: state.video.mediaId,
      customAudioId: state.customAudio ? state.customAudio.mediaId : null,
      startTime: state.startTime,
      duration: Math.max(0.5, Number((state.endTime - state.startTime).toFixed(2))),
      fitMode: state.fitMode,
      zoom: state.zoom,
      panX: state.panX,
      panY: state.panY,
      shape: 'rounded',
      bottomText: el.inputBottomText.value.trim(),
      speed: state.speed,
      audioEnabled: state.audioEnabled,
      voiceEffect: voiceFx,
      stickerTitle: (state.video.originalName || 'Figurinha').replace(/[.][a-z0-9]+$/i, '')
    };

    try {
      const resp = await fetch('/api/process', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload)
      });
      const result = await resp.json();
      if (!resp.ok) throw new Error(result.error || 'Erro ao criar figurinha.');

      state.currentResult = result;
      addStickerToPack(result);
      showResultScreen(result);
      announce('Figurinha com áudio pronta!');
    } catch (err) {
      showError(err.message);
    } finally {
      el.btnSubmitSlice.disabled = false;
      el.processProgressWrap.hidden = true;
    }
  });

  function showResultScreen(result) {
    const { specs } = result;
    switchView('result');

    el.resultWebpImg.src = `${result.webpUrl}?t=${Date.now()}`;
    const dlName = encodeURIComponent(result.slug || 'figurinha-com-som');
    el.btnDownloadForWa.href = `${result.mp4Url}?download=1&name=${dlName}`;

    if (specs.hasAudio && result.mp3Url) {
      el.resultAudioEl.src = result.mp3Url;
      el.unifiedSoundBadge.hidden = false;
      el.unifiedSoundBadge.classList.remove('is-playing');
      el.unifiedSpeakerIcon.textContent = '🔊';
      el.unifiedSpeakerText.textContent = 'Toque p/ ouvir';
      el.resultMetaPill.textContent = `512×512 · ${specs.durationSec}s · Com áudio integrado (${specs.webpKb} KB)`;
    } else {
      el.resultAudioEl.removeAttribute('src');
      el.unifiedSoundBadge.hidden = true;
      el.resultMetaPill.textContent = `512×512 · ${specs.durationSec}s · Figurinha animada (${specs.webpKb} KB)`;
    }
  }

  // Tap unified sticker to play animation + sound together as ONE sticker (just like WhatsApp 2026!)
  el.btnPlayUnifiedSticker.addEventListener('click', () => {
    const res = state.currentResult;
    if (!res || !res.specs.hasAudio) return;

    if (el.resultAudioEl.paused) {
      // Restart animated WebP from frame 1 together with audio
      el.resultWebpImg.src = `${res.webpUrl}?play=${Date.now()}`;
      el.resultAudioEl.currentTime = 0;
      el.resultAudioEl.play().catch(() => {});
    } else {
      el.resultAudioEl.pause();
    }
  });

  el.resultAudioEl.addEventListener('play', () => {
    el.unifiedSoundBadge.classList.add('is-playing');
    el.unifiedSpeakerIcon.textContent = '🔊';
    el.unifiedSpeakerText.textContent = 'Tocando som...';
  });

  const resetBadge = () => {
    el.unifiedSoundBadge.classList.remove('is-playing');
    el.unifiedSpeakerIcon.textContent = '🔊';
    el.unifiedSpeakerText.textContent = 'Toque p/ ouvir';
  };
  el.resultAudioEl.addEventListener('pause', resetBadge);
  el.resultAudioEl.addEventListener('ended', resetBadge);

  // FIXED SHARE TO WHATSAPP: Share ONE single unified video/mp4 file (never mixed .webp + .ogg!)
  el.btnShareSingle.addEventListener('click', async () => {
    const res = state.currentResult;
    if (!res || !res.mp4Url) return;
    clearError();
    el.btnShareSingle.disabled = true;

    try {
      const resp = await fetch(res.mp4Url);
      const blob = await resp.blob();
      const singleFile = new File([blob], `${res.slug || 'figurinha'}.mp4`, { type: 'video/mp4' });

      if (navigator.canShare && navigator.canShare({ files: [singleFile] })) {
        await navigator.share({
          files: [singleFile]
        });
      } else {
        // Fallback: direct download
        el.btnDownloadForWa.click();
      }
    } catch (err) {
      if (err && err.name === 'AbortError') return;
      el.btnDownloadForWa.click();
    } finally {
      el.btnShareSingle.disabled = false;
    }
  });

  // PACK MANAGEMENT (.wastickers with official 2026 sound_file .opus)
  function addStickerToPack(res) {
    state.packStickers.unshift(res);
    if (state.packStickers.length > 30) state.packStickers.length = 30;
    updatePackUI();
  }

  function updatePackUI() {
    const count = state.packStickers.length;
    el.packCountBadge.textContent = String(count);
    el.btnExportWastickers.disabled = count === 0;
    el.btnExportZip.disabled = count === 0;
  }

  function renderPackModal() {
    updatePackUI();
    if (!state.packStickers.length) {
      el.packEmptyMsg.hidden = false;
      el.packList.hidden = true;
      el.packList.innerHTML = '';
      return;
    }

    el.packEmptyMsg.hidden = true;
    el.packList.hidden = false;
    el.packList.innerHTML = '';

    state.packStickers.forEach((st) => {
      const li = document.createElement('li');
      li.className = 'pack-card';

      const img = document.createElement('img');
      img.src = st.webpUrl;
      img.alt = st.title;
      img.width = 80;
      img.height = 80;

      const tag = document.createElement('span');
      tag.className = 'pack-card-tag';
      tag.textContent = st.specs.hasAudio ? `🔊 ${st.specs.durationSec}s` : `${st.specs.durationSec}s`;

      const del = document.createElement('button');
      del.type = 'button';
      del.className = 'pack-del-btn';
      del.setAttribute('aria-label', 'Remover figurinha do pacote');
      del.textContent = '✕';
      del.addEventListener('click', () => {
        state.packStickers = state.packStickers.filter((x) => x.stickerId !== st.stickerId);
        renderPackModal();
      });

      li.append(img, tag, del);
      el.packList.appendChild(li);
    });
  }

  el.btnOpenPack.addEventListener('click', () => {
    renderPackModal();
    el.packDialog.showModal();
  });

  async function downloadPack(format) {
    if (!state.packStickers.length) return;
    const btn = format === 'wastickers' ? el.btnExportWastickers : el.btnExportZip;
    btn.disabled = true;

    try {
      const resp = await fetch('/api/pack/export', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          stickerIds: state.packStickers.map((s) => s.stickerId),
          packName: el.inputPackName.value.trim() || 'Minhas Figurinhas com Som',
          format
        })
      });
      if (!resp.ok) throw new Error('Falha ao gerar pacote.');
      const blob = await resp.blob();
      const ext = format === 'wastickers' ? 'wastickers' : 'zip';
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `figurinhas-com-som.${ext}`;
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 4000);
    } catch (err) {
      showError(err.message);
    } finally {
      updatePackUI();
    }
  }

  el.btnExportWastickers.addEventListener('click', () => downloadPack('wastickers'));
  el.btnExportZip.addEventListener('click', () => downloadPack('zip'));
})();
