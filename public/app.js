'use strict';

(() => {
  // Progressive enhancement fallback for <dialog closedby="any">
  if (typeof HTMLDialogElement !== 'undefined' && !('closedBy' in HTMLDialogElement.prototype)) {
    const isOutside = (e, dialog) => {
      const r = dialog.getBoundingClientRect();
      return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
    };
    for (const dialog of document.querySelectorAll('dialog[closedby="any"]')) {
      let pressedOutside = false;
      dialog.addEventListener('pointerdown', (e) => {
        pressedOutside = isOutside(e, dialog);
      });
      dialog.addEventListener('pointerup', (e) => {
        if (pressedOutside && isOutside(e, dialog)) dialog.close();
      });
    }
  }

  // Application State
  const state = {
    video: null, // { mediaId, mediaUrl, duration, width, height, hasAudio, originalName }
    customAudio: null, // { mediaId, originalName }
    panX: 0, // -1 .. 1
    panY: 0, // -1 .. 1
    zoom: 1,
    fitMode: 'cover',
    shape: 'rounded',
    startTime: 0,
    duration: 3.5,
    speed: 1,
    boomerang: false,
    currentResult: null,
    packStickers: [], // Array of processed sticker results
    micRecorder: null,
    micChunks: []
  };

  // DOM Elements
  const el = {
    announcer: document.getElementById('live-announcer'),
    errorBanner: document.getElementById('error-banner'),
    errorText: document.getElementById('error-banner-text'),
    btnDismissError: document.getElementById('btn-dismiss-error'),

    uploadStage: document.getElementById('upload-stage'),
    dropzone: document.getElementById('dropzone'),
    inputVideoFile: document.getElementById('input-video-file'),
    inputCameraFile: document.getElementById('input-camera-file'),
    btnLoadDemo: document.getElementById('btn-load-demo'),
    uploadProgressWrap: document.getElementById('upload-progress-wrap'),
    uploadProgressBar: document.getElementById('upload-progress-bar'),
    uploadProgressPct: document.getElementById('upload-progress-pct'),
    uploadProgressLabel: document.getElementById('upload-progress-label'),

    workspaceGrid: document.getElementById('workspace-grid'),
    sourceFileMeta: document.getElementById('source-file-meta'),
    btnChangeVideo: document.getElementById('btn-change-video'),

    stickerStage: document.getElementById('sticker-stage'),
    videoBlur: document.getElementById('editor-video'),
    videoMain: document.getElementById('editor-video-main'),
    previewTopCaption: document.getElementById('preview-top-caption'),
    previewBottomCaption: document.getElementById('preview-bottom-caption'),
    stageDurationPill: document.getElementById('stage-duration-pill'),
    stageDragHint: document.getElementById('stage-drag-hint'),
    btnTogglePlay: document.getElementById('btn-toggle-play'),
    iconPlayState: document.getElementById('icon-play-state'),
    btnToggleMute: document.getElementById('btn-toggle-mute'),
    iconMuteState: document.getElementById('icon-mute-state'),

    editorForm: document.getElementById('editor-form'),
    rangeStart: document.getElementById('range-start'),
    valStart: document.getElementById('val-start'),
    rangeDuration: document.getElementById('range-duration'),
    valDuration: document.getElementById('val-duration'),
    zoomWrap: document.getElementById('zoom-controls-wrap'),
    rangeZoom: document.getElementById('range-zoom'),
    valZoom: document.getElementById('val-zoom'),
    btnResetCrop: document.getElementById('btn-reset-crop'),
    selectSpeed: document.getElementById('select-speed'),
    chkBoomerang: document.getElementById('chk-boomerang'),

    inputTopText: document.getElementById('input-top-text'),
    inputBottomText: document.getElementById('input-bottom-text'),

    chkAudioEnabled: document.getElementById('chk-audio-enabled'),
    audioSettingsBody: document.getElementById('audio-settings-body'),
    rangeVolume: document.getElementById('range-volume'),
    valVolume: document.getElementById('val-volume'),
    chkFadeAudio: document.getElementById('chk-fade-audio'),
    customAudioBadge: document.getElementById('custom-audio-badge'),
    btnRecordMic: document.getElementById('btn-record-mic'),
    micBtnLabel: document.getElementById('mic-btn-label'),
    inputCustomAudio: document.getElementById('input-custom-audio'),
    btnClearCustomAudio: document.getElementById('btn-clear-custom-audio'),

    inputStickerTitle: document.getElementById('input-sticker-title'),
    processProgressWrap: document.getElementById('process-progress-wrap'),
    processProgressLabel: document.getElementById('process-progress-label'),
    btnGenerateSticker: document.getElementById('btn-generate-sticker'),

    resultPanel: document.getElementById('result-panel'),
    resultSpecSummary: document.getElementById('result-spec-summary'),
    whatsappValidBadge: document.getElementById('whatsapp-valid-badge'),
    btnStickerTapPlay: document.getElementById('btn-sticker-tap-play'),
    resultWebpImg: document.getElementById('result-webp-img'),
    stickerTapHint: document.getElementById('sticker-tap-hint'),
    waVoiceBubble: document.getElementById('wa-voice-bubble'),
    btnVoicePlay: document.getElementById('btn-voice-play'),
    voicePlayIcon: document.getElementById('voice-play-icon'),
    waWaveformBars: document.getElementById('wa-waveform-bars'),
    waVoiceTimer: document.getElementById('wa-voice-timer'),
    resultAudioPlayer: document.getElementById('result-audio-player'),

    metricDim: document.getElementById('metric-dim'),
    metricSize: document.getElementById('metric-size'),
    metricAudio: document.getElementById('metric-audio'),
    metricFps: document.getElementById('metric-fps'),

    btnNativeShareCombo: document.getElementById('btn-native-share-combo'),
    btnShareOnlySticker: document.getElementById('btn-share-only-sticker'),
    btnShareOnlyAudio: document.getElementById('btn-share-only-audio'),
    linkDlWebp: document.getElementById('link-dl-webp'),
    linkDlOgg: document.getElementById('link-dl-ogg'),
    linkDlMp3: document.getElementById('link-dl-mp3'),
    linkDlMp4: document.getElementById('link-dl-mp4'),
    btnViewPackAfter: document.getElementById('btn-view-pack-after'),

    btnOpenPack: document.getElementById('btn-open-pack'),
    packCountBadge: document.getElementById('pack-count-badge'),
    packDialog: document.getElementById('pack-dialog'),
    inputPackName: document.getElementById('input-pack-name'),
    inputPackAuthor: document.getElementById('input-pack-author'),
    packEmptyState: document.getElementById('pack-empty-state'),
    packItemsList: document.getElementById('pack-items-list'),
    btnExportWastickers: document.getElementById('btn-export-wastickers'),
    btnExportZip: document.getElementById('btn-export-zip'),

    btnOpenGuide: document.getElementById('btn-open-guide'),
    guideDialog: document.getElementById('guide-dialog')
  };

  function announce(msg) {
    if (el.announcer) el.announcer.textContent = msg;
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

  // Dialog lifecycle helpers
  for (const dlg of [el.packDialog, el.guideDialog]) {
    dlg.addEventListener('close', () => {
      dlg.returnValue = '';
    });
  }

  el.btnOpenPack.addEventListener('click', () => {
    renderPackList();
    el.packDialog.showModal();
  });

  el.btnViewPackAfter.addEventListener('click', () => {
    renderPackList();
    el.packDialog.showModal();
  });

  el.btnOpenGuide.addEventListener('click', () => {
    el.guideDialog.showModal();
  });

  // Accessible Tabs (ArrowLeft/ArrowRight + Home/End keyboard navigation)
  const tabButtons = Array.from(document.querySelectorAll('[role="tab"]'));
  const tabPanels = Array.from(document.querySelectorAll('[role="tabpanel"]'));

  function activateTab(targetTab, moveFocus = false) {
    for (const btn of tabButtons) {
      const selected = btn === targetTab;
      btn.setAttribute('aria-selected', String(selected));
      btn.tabIndex = selected ? 0 : -1;
    }
    for (const panel of tabPanels) {
      panel.hidden = panel.id !== targetTab.getAttribute('aria-controls');
    }
    if (moveFocus) targetTab.focus();
  }

  tabButtons.forEach((btn, idx) => {
    btn.addEventListener('click', () => activateTab(btn, false));
    btn.addEventListener('keydown', (e) => {
      let nextIdx = null;
      if (e.key === 'ArrowRight') nextIdx = (idx + 1) % tabButtons.length;
      else if (e.key === 'ArrowLeft') nextIdx = (idx - 1 + tabButtons.length) % tabButtons.length;
      else if (e.key === 'Home') nextIdx = 0;
      else if (e.key === 'End') nextIdx = tabButtons.length - 1;
      if (nextIdx !== null) {
        e.preventDefault();
        activateTab(tabButtons[nextIdx], true);
      }
    });
  });

  // Upload Video via XHR so mobile users get real upload percentage progress
  function uploadMediaFile(file, kind = 'video') {
    return new Promise((resolve, reject) => {
      const formData = new FormData();
      formData.append('media', file);
      formData.append('kind', kind);

      const xhr = new XMLHttpRequest();
      xhr.open('POST', '/api/upload');

      if (kind === 'video') {
        el.uploadProgressWrap.hidden = false;
        el.uploadProgressLabel.textContent = 'Enviando e analisando vídeo...';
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
          if (xhr.status >= 200 && xhr.status < 300) {
            resolve(data);
          } else {
            reject(new Error(data.error || 'Erro ao enviar arquivo.'));
          }
        } catch (_err) {
          reject(new Error('Resposta inválida do servidor.'));
        }
      });

      xhr.addEventListener('error', () => {
        el.uploadProgressWrap.hidden = true;
        reject(new Error('Falha de conexão durante o envio.'));
      });

      xhr.send(formData);
    });
  }

  async function handleSelectedVideoFile(file) {
    if (!file) return;
    clearError();
    try {
      const info = await uploadMediaFile(file, 'video');
      enterEditorWithVideo(info);
    } catch (err) {
      showError(err.message);
    }
  }

  el.inputVideoFile.addEventListener('change', (e) => {
    const file = e.target.files && e.target.files[0];
    handleSelectedVideoFile(file);
    e.target.value = '';
  });

  el.inputCameraFile.addEventListener('change', (e) => {
    const file = e.target.files && e.target.files[0];
    handleSelectedVideoFile(file);
    e.target.value = '';
  });

  // Drag and drop on upload card
  ['dragenter', 'dragover'].forEach((evt) => {
    el.dropzone.addEventListener(evt, (e) => {
      e.preventDefault();
      el.dropzone.classList.add('is-dragover');
    });
  });
  ['dragleave', 'drop'].forEach((evt) => {
    el.dropzone.addEventListener(evt, (e) => {
      e.preventDefault();
      el.dropzone.classList.remove('is-dragover');
    });
  });
  el.dropzone.addEventListener('drop', (e) => {
    const file = e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files[0];
    if (file) handleSelectedVideoFile(file);
  });

  // Discover any video attached by the user via the chat '+' button
  const chatUploadsBox = document.getElementById('chat-uploads-box');
  const chatUploadsList = document.getElementById('chat-uploads-list');
  const inputVideoUrl = document.getElementById('input-video-url');
  const btnImportUrl = document.getElementById('btn-import-url');

  async function refreshChatUploads() {
    if (!chatUploadsBox || !chatUploadsList) return;
    try {
      const resp = await fetch('/api/chat-uploads');
      if (!resp.ok) return;
      const data = await resp.json();
      const videos = Array.isArray(data.videos) ? data.videos : [];
      if (!videos.length) {
        chatUploadsBox.hidden = true;
        return;
      }
      chatUploadsBox.hidden = false;
      chatUploadsList.innerHTML = '';
      videos.forEach((v) => {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'chat-upload-item-btn';
        const mb = (v.size / (1024 * 1024)).toFixed(1);
        btn.innerHTML = `<span>🎬 ${v.name}</span><span class="mono-tag">${mb} MB →</span>`;
        btn.addEventListener('click', async () => {
          clearError();
          btn.disabled = true;
          try {
            const r = await fetch('/api/import-chat-upload', {
              method: 'POST',
              headers: { 'Content-Type': 'application/json' },
              body: JSON.stringify({ relPath: v.relPath })
            });
            const info = await r.json();
            if (!r.ok) throw new Error(info.error || 'Erro ao abrir vídeo.');
            enterEditorWithVideo(info);
          } catch (err) {
            showError(err.message);
          } finally {
            btn.disabled = false;
          }
        });
        chatUploadsList.appendChild(btn);
      });
    } catch (_e) {
      // ignore background discovery errors
    }
  }

  refreshChatUploads();
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) refreshChatUploads();
  });

  if (btnImportUrl && inputVideoUrl) {
    btnImportUrl.addEventListener('click', async () => {
      const url = inputVideoUrl.value.trim();
      if (!url) {
        showError('Cole um link direto de vídeo (.mp4 ou .webm).');
        return;
      }
      clearError();
      btnImportUrl.disabled = true;
      el.uploadProgressWrap.hidden = false;
      el.uploadProgressLabel.textContent = 'Baixando vídeo do link...';
      el.uploadProgressBar.removeAttribute('value');
      el.uploadProgressPct.textContent = '';

      try {
        const resp = await fetch('/api/import-url', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ url })
        });
        const info = await resp.json();
        if (!resp.ok) throw new Error(info.error || 'Falha ao carregar link.');
        enterEditorWithVideo(info);
      } catch (err) {
        showError(err.message);
      } finally {
        btnImportUrl.disabled = false;
        el.uploadProgressWrap.hidden = true;
      }
    });
  }

  // Instant 1-tap Demo Video loader
  el.btnLoadDemo.addEventListener('click', async () => {
    clearError();
    el.btnLoadDemo.disabled = true;
    el.uploadProgressWrap.hidden = false;
    el.uploadProgressLabel.textContent = 'Preparando vídeo exemplo com áudio...';
    el.uploadProgressBar.removeAttribute('value');
    el.uploadProgressPct.textContent = '';

    try {
      const resp = await fetch('/api/demo-video', { method: 'POST' });
      const text = await resp.text();
      let data = {};
      try {
        data = JSON.parse(text);
      } catch (_parseErr) {
        throw new Error(`Servidor retornou erro (${resp.status}).`);
      }
      if (!resp.ok) throw new Error(data.error || 'Falha ao carregar exemplo.');
      enterEditorWithVideo(data);
    } catch (err) {
      showError(err.message);
    } finally {
      el.btnLoadDemo.disabled = false;
      el.uploadProgressWrap.hidden = true;
    }
  });

  el.btnChangeVideo.addEventListener('click', () => {
    el.videoMain.pause();
    el.videoBlur.pause();
    el.resultAudioPlayer.pause();
    el.workspaceGrid.hidden = true;
    el.uploadStage.hidden = false;
    announce('Selecione um novo vídeo para editar.');
  });

  function enterEditorWithVideo(videoInfo) {
    state.video = videoInfo;
    state.customAudio = null;
    state.panX = 0;
    state.panY = 0;
    state.zoom = 1;
    state.startTime = 0;
    state.duration = Number(Math.min(3.5, Math.max(0.5, videoInfo.duration)).toFixed(1));

    el.rangeStart.max = String(Math.max(0, Number((videoInfo.duration - 0.4).toFixed(1))));
    el.rangeStart.value = '0';
    el.valStart.textContent = '0.0s';

    const maxClip = Math.min(9.5, Number(videoInfo.duration.toFixed(1)));
    el.rangeDuration.max = String(Math.max(0.5, maxClip));
    el.rangeDuration.value = String(state.duration);
    el.valDuration.textContent = `${state.duration.toFixed(1)}s`;

    el.rangeZoom.value = '1';
    el.valZoom.textContent = '1.0×';

    const audioTag = videoInfo.hasAudio ? 'com áudio' : 'sem áudio (você pode dublar na aba Áudio)';
    el.sourceFileMeta.textContent = `${videoInfo.originalName} • ${videoInfo.width}×${videoInfo.height} • ${videoInfo.duration.toFixed(1)}s (${audioTag})`;
    el.customAudioBadge.textContent = videoInfo.hasAudio ? 'Usando som do vídeo' : 'Vídeo sem som';
    el.btnClearCustomAudio.hidden = true;

    const baseName = (videoInfo.originalName || 'Figurinha')
      .replace(/[.][a-z0-9]+$/i, '')
      .slice(0, 32);
    el.inputStickerTitle.value = baseName || 'Figurinha Meme';

    el.videoMain.src = videoInfo.mediaUrl;
    el.videoBlur.src = videoInfo.mediaUrl;
    el.videoMain.muted = false;
    el.iconMuteState.textContent = '🔊';
    el.btnToggleMute.setAttribute('aria-pressed', 'false');

    el.uploadStage.hidden = true;
    el.workspaceGrid.hidden = false;

    updateStageVisuals();
    updateCaptionsPreview();

    el.videoMain.currentTime = 0;
    el.videoBlur.currentTime = 0;
    el.videoMain.play().catch(() => {
      // Autoplay with sound may be blocked prior to gesture; fall back to muted preview
      el.videoMain.muted = true;
      el.iconMuteState.textContent = '🔇';
      el.btnToggleMute.setAttribute('aria-pressed', 'true');
      el.videoMain.play().catch(() => {});
    });
    el.videoBlur.play().catch(() => {});
    el.iconPlayState.textContent = '❚❚';

    announce('Vídeo carregado no estúdio 512 por 512.');
  }

  // Loop preview strictly within [startTime, startTime + duration]
  el.videoMain.addEventListener('timeupdate', () => {
    if (!state.video) return;
    const clipEnd = Math.min(state.video.duration, state.startTime + state.duration);
    if (el.videoMain.currentTime >= clipEnd || el.videoMain.currentTime < state.startTime - 0.15) {
      el.videoMain.currentTime = state.startTime;
      el.videoBlur.currentTime = state.startTime;
      if (!el.videoMain.paused) {
        el.videoMain.play().catch(() => {});
        el.videoBlur.play().catch(() => {});
      }
    }
  });

  el.btnTogglePlay.addEventListener('click', () => {
    if (el.videoMain.paused) {
      el.videoMain.play().catch(() => {});
      el.videoBlur.play().catch(() => {});
      el.iconPlayState.textContent = '❚❚';
      el.btnTogglePlay.setAttribute('aria-label', 'Pausar prévia');
    } else {
      el.videoMain.pause();
      el.videoBlur.pause();
      el.iconPlayState.textContent = '▶';
      el.btnTogglePlay.setAttribute('aria-label', 'Reproduzir prévia');
    }
  });

  el.btnToggleMute.addEventListener('click', () => {
    el.videoMain.muted = !el.videoMain.muted;
    const muted = el.videoMain.muted;
    el.iconMuteState.textContent = muted ? '🔇' : '🔊';
    el.btnToggleMute.setAttribute('aria-pressed', String(muted));
  });

  // Update Live 512x512 Preview Transform (matching FFmpeg crop math!)
  function updateStageVisuals() {
    el.stickerStage.className = `sticker-stage shape-${state.shape} fit-${state.fitMode}`;
    el.zoomWrap.hidden = state.fitMode !== 'cover';
    el.stageDragHint.hidden = state.fitMode !== 'cover';

    if (state.fitMode === 'cover' && state.video) {
      const vw = state.video.width || 512;
      const vh = state.video.height || 512;
      const aspect = vw / vh;
      // Calculate exact normalized shift range matching server crop formula
      const scaledShort = 512 * state.zoom;
      const scaledW = aspect >= 1 ? scaledShort * aspect : scaledShort;
      const scaledH = aspect >= 1 ? scaledShort : scaledShort / aspect;
      const maxShiftPctX = Math.max(0, ((scaledW - 512) / 2 / 512) * 100);
      const maxShiftPctY = Math.max(0, ((scaledH - 512) / 2 / 512) * 100);

      const tx = (-state.panX * maxShiftPctX).toFixed(2);
      const ty = (-state.panY * maxShiftPctY).toFixed(2);
      el.videoMain.style.transform = `translate(${tx}%, ${ty}%) scale(${state.zoom})`;
    } else {
      el.videoMain.style.transform = 'none';
    }

    const mult = (state.boomerang ? 2 : 1) / state.speed;
    const finalDur = Math.min(9.5, state.duration * mult);
    el.stageDurationPill.textContent = `${finalDur.toFixed(1)}s • 512×512`;
  }

  // Interactive Pointer Drag to Pan Video inside 1:1 Sticker Stage
  let dragState = null;
  el.stickerStage.addEventListener('pointerdown', (e) => {
    if (state.fitMode !== 'cover' || e.target.closest('button')) return;
    el.stickerStage.setPointerCapture(e.pointerId);
    dragState = {
      startX: e.clientX,
      startY: e.clientY,
      initialPanX: state.panX,
      initialPanY: state.panY,
      boxSize: el.stickerStage.clientWidth || 300
    };
  });

  el.stickerStage.addEventListener('pointermove', (e) => {
    if (!dragState) return;
    const dx = (e.clientX - dragState.startX) / (dragState.boxSize * 0.42);
    const dy = (e.clientY - dragState.startY) / (dragState.boxSize * 0.42);
    state.panX = Math.max(-1, Math.min(1, dragState.initialPanX - dx));
    state.panY = Math.max(-1, Math.min(1, dragState.initialPanY - dy));
    updateStageVisuals();
  });

  ['pointerup', 'pointercancel'].forEach((evt) => {
    el.stickerStage.addEventListener(evt, () => {
      dragState = null;
    });
  });

  // Trimmer, Framing, Speed, Shape controls
  el.rangeStart.addEventListener('input', () => {
    state.startTime = Number(el.rangeStart.value);
    el.valStart.textContent = `${state.startTime.toFixed(1)}s`;
    if (state.video) {
      el.videoMain.currentTime = state.startTime;
      el.videoBlur.currentTime = state.startTime;
    }
  });

  el.rangeDuration.addEventListener('input', () => {
    state.duration = Number(el.rangeDuration.value);
    el.valDuration.textContent = `${state.duration.toFixed(1)}s`;
    document.querySelectorAll('.preset-chip').forEach((c) => {
      c.classList.toggle('is-active', Math.abs(Number(c.dataset.duration) - state.duration) < 0.15);
    });
    updateStageVisuals();
  });

  document.querySelectorAll('.preset-chip').forEach((chip) => {
    chip.addEventListener('click', () => {
      if (!state.video) return;
      const target = Math.min(9.5, state.video.duration, Number(chip.dataset.duration));
      state.duration = Number(target.toFixed(1));
      el.rangeDuration.value = String(state.duration);
      el.valDuration.textContent = `${state.duration.toFixed(1)}s`;
      document.querySelectorAll('.preset-chip').forEach((c) => c.classList.remove('is-active'));
      chip.classList.add('is-active');
      updateStageVisuals();
    });
  });

  document.querySelectorAll('input[name="fitMode"]').forEach((radio) => {
    radio.addEventListener('change', () => {
      state.fitMode = radio.value;
      updateStageVisuals();
    });
  });

  document.querySelectorAll('input[name="shape"]').forEach((radio) => {
    radio.addEventListener('change', () => {
      state.shape = radio.value;
      updateStageVisuals();
    });
  });

  el.rangeZoom.addEventListener('input', () => {
    state.zoom = Number(el.rangeZoom.value);
    el.valZoom.textContent = `${state.zoom.toFixed(2).replace(/0$/, '')}×`;
    updateStageVisuals();
  });

  el.btnResetCrop.addEventListener('click', () => {
    state.panX = 0;
    state.panY = 0;
    state.zoom = 1;
    el.rangeZoom.value = '1';
    el.valZoom.textContent = '1.0×';
    updateStageVisuals();
  });

  el.selectSpeed.addEventListener('change', () => {
    state.speed = Number(el.selectSpeed.value) || 1;
    el.videoMain.playbackRate = state.speed;
    el.videoBlur.playbackRate = state.speed;
    updateStageVisuals();
  });

  el.chkBoomerang.addEventListener('change', () => {
    state.boomerang = el.chkBoomerang.checked;
    updateStageVisuals();
  });

  // Live Captions Preview
  function updateCaptionsPreview() {
    const style = (document.querySelector('input[name="textStyle"]:checked') || {}).value || 'meme';
    const size = (document.querySelector('input[name="textSize"]:checked') || {}).value || 'md';
    el.previewTopCaption.textContent = el.inputTopText.value.trim();
    el.previewBottomCaption.textContent = el.inputBottomText.value.trim();
    el.previewTopCaption.className = `stage-caption caption-top style-${style} size-${size}`;
    el.previewBottomCaption.className = `stage-caption caption-bottom style-${style} size-${size}`;
  }

  el.inputTopText.addEventListener('input', updateCaptionsPreview);
  el.inputBottomText.addEventListener('input', updateCaptionsPreview);
  document.querySelectorAll('input[name="textStyle"], input[name="textSize"]').forEach((r) => {
    r.addEventListener('change', updateCaptionsPreview);
  });

  document.querySelectorAll('.phrase-chip').forEach((chip) => {
    chip.addEventListener('click', () => {
      if (chip.dataset.clear) {
        el.inputTopText.value = '';
        el.inputBottomText.value = '';
      } else if (chip.dataset.bottom) {
        el.inputBottomText.value = chip.dataset.bottom;
      }
      updateCaptionsPreview();
    });
  });

  // Audio settings & Voice Dubbing Recorder
  el.chkAudioEnabled.addEventListener('change', () => {
    el.audioSettingsBody.hidden = !el.chkAudioEnabled.checked;
  });

  el.rangeVolume.addEventListener('input', () => {
    el.valVolume.textContent = `${Math.round(Number(el.rangeVolume.value) * 100)}%`;
  });

  el.inputCustomAudio.addEventListener('change', async (e) => {
    const file = e.target.files && e.target.files[0];
    e.target.value = '';
    if (!file) return;
    clearError();
    try {
      const uploaded = await uploadMediaFile(file, 'audio');
      state.customAudio = uploaded;
      el.customAudioBadge.textContent = `Áudio: ${uploaded.originalName.slice(0, 20)}`;
      el.btnClearCustomAudio.hidden = false;
      announce('Áudio personalizado aplicado.');
    } catch (err) {
      showError(err.message);
    }
  });

  el.btnClearCustomAudio.addEventListener('click', () => {
    state.customAudio = null;
    el.customAudioBadge.textContent =
      state.video && state.video.hasAudio ? 'Usando som do vídeo' : 'Vídeo sem som';
    el.btnClearCustomAudio.hidden = true;
  });

  el.btnRecordMic.addEventListener('click', async () => {
    clearError();
    if (state.micRecorder && state.micRecorder.state === 'recording') {
      state.micRecorder.stop();
      return;
    }

    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      showError('Seu navegador não suporta gravação direta de microfone. Use "Subir áudio".');
      return;
    }

    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      state.micChunks = [];
      const recorder = new MediaRecorder(stream);
      state.micRecorder = recorder;

      recorder.addEventListener('dataavailable', (e) => {
        if (e.data && e.data.size > 0) state.micChunks.push(e.data);
      });

      recorder.addEventListener('stop', async () => {
        stream.getTracks().forEach((t) => t.stop());
        el.btnRecordMic.classList.remove('is-recording');
        el.micBtnLabel.textContent = '🎙️ Gravar voz';

        if (!state.micChunks.length) return;
        const blob = new Blob(state.micChunks, { type: recorder.mimeType || 'audio/webm' });
        const ext = blob.type.includes('ogg') ? '.ogg' : blob.type.includes('mp4') ? '.m4a' : '.webm';
        const voiceFile = new File([blob], `dublagem-voz${ext}`, { type: blob.type });
        try {
          const uploaded = await uploadMediaFile(voiceFile, 'audio');
          state.customAudio = uploaded;
          el.customAudioBadge.textContent = 'Voz gravada ativa';
          el.btnClearCustomAudio.hidden = false;
          announce('Gravação de voz salva para a figurinha.');
        } catch (err) {
          showError(err.message);
        }
      });

      recorder.start();
      el.btnRecordMic.classList.add('is-recording');
      el.micBtnLabel.textContent = '⏹ Parar gravação';
      announce('Gravando microfone. Toque novamente para parar.');
    } catch (_err) {
      showError('Permissão de microfone negada ou indisponível neste dispositivo.');
    }
  });

  // PROCESS STICKER + AUDIO ON BACKEND
  el.editorForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (!state.video) return;
    clearError();

    el.btnGenerateSticker.disabled = true;
    el.processProgressWrap.hidden = false;
    el.processProgressLabel.textContent = 'Otimizando WebP 512×512 (<500 KB) e áudio Opus...';

    const payload = {
      videoId: state.video.mediaId,
      customAudioId: state.customAudio ? state.customAudio.mediaId : null,
      startTime: state.startTime,
      duration: state.duration,
      fitMode: state.fitMode,
      zoom: state.zoom,
      panX: state.panX,
      panY: state.panY,
      shape: state.shape,
      topText: el.inputTopText.value.trim(),
      bottomText: el.inputBottomText.value.trim(),
      textStyle: (document.querySelector('input[name="textStyle"]:checked') || {}).value || 'meme',
      textSize: (document.querySelector('input[name="textSize"]:checked') || {}).value || 'md',
      speed: state.speed,
      boomerang: state.boomerang,
      audioEnabled: el.chkAudioEnabled.checked,
      volume: Number(el.rangeVolume.value) || 1,
      voiceEffect: (document.querySelector('input[name="voiceEffect"]:checked') || {}).value || 'normal',
      fadeAudio: el.chkFadeAudio.checked,
      stickerTitle: el.inputStickerTitle.value.trim() || 'Figurinha'
    };

    try {
      const resp = await fetch('/api/process', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload)
      });
      const result = await resp.json();
      if (!resp.ok) throw new Error(result.error || 'Erro ao processar figurinha.');

      state.currentResult = result;
      addResultToPack(result);
      renderProcessedResult(result);
      announce(`Figurinha ${result.specs.webpKb} kilobytes criada com sucesso e adicionada ao pacote.`);
    } catch (err) {
      showError(err.message);
    } finally {
      el.btnGenerateSticker.disabled = false;
      el.processProgressWrap.hidden = true;
    }
  });

  function formatSecTimer(sec) {
    const total = Math.max(1, Math.round(Number(sec) || 1));
    const m = Math.floor(total / 60);
    const s = String(total % 60).padStart(2, '0');
    return `${m}:${s}`;
  }

  function renderWaveform(peaks) {
    el.waWaveformBars.innerHTML = '';
    const arr = Array.isArray(peaks) && peaks.length ? peaks : Array.from({ length: 32 }, () => 0.4);
    arr.forEach((p) => {
      const bar = document.createElement('span');
      bar.className = 'wa-wave-bar';
      bar.style.height = `${Math.round(Math.max(16, Math.min(100, p * 100)))}%`;
      el.waWaveformBars.appendChild(bar);
    });
  }

  function renderProcessedResult(result) {
    const { specs } = result;
    el.workspaceGrid.classList.add('has-result');
    el.resultPanel.hidden = false;

    // Cache-busted animated WebP display
    el.resultWebpImg.src = `${result.webpUrl}?t=${Date.now()}`;
    el.resultSpecSummary.textContent = `${specs.width}×${specs.height} px • ${specs.webpKb} KB / 500 KB • ${specs.durationSec}s`;
    el.whatsappValidBadge.textContent = specs.whatsappValid ? '✓ Válida (<500 KB)' : 'Atenção tamanho';

    el.metricDim.textContent = `${specs.width}×${specs.height}`;
    el.metricSize.textContent = `${specs.webpKb} KB`;
    el.metricAudio.textContent = specs.hasAudio ? `${specs.oggKb} KB` : 'Sem som';
    el.metricFps.textContent = `${specs.fps} fps`;

    // Download links
    const dlSlug = encodeURIComponent(result.slug || 'figurinha');
    el.linkDlWebp.href = `${result.webpUrl}?download=1&name=${dlSlug}`;

    if (specs.hasAudio && result.oggUrl && result.mp3Url) {
      el.waVoiceBubble.hidden = false;
      el.stickerTapHint.textContent = '🔊 Toque p/ ouvir';
      el.resultAudioPlayer.src = result.mp3Url;
      el.waVoiceTimer.textContent = formatSecTimer(specs.durationSec);
      renderWaveform(result.waveform);

      el.linkDlOgg.href = `${result.oggUrl}?download=1&name=${dlSlug}-voz-whatsapp`;
      el.linkDlMp3.href = `${result.mp3Url}?download=1&name=${dlSlug}-audio`;
      el.linkDlOgg.hidden = false;
      el.linkDlMp3.hidden = false;
      el.btnShareOnlyAudio.hidden = false;

      if (result.mp4Url) {
        el.linkDlMp4.href = `${result.mp4Url}?download=1&name=${dlSlug}-video-som`;
        el.linkDlMp4.hidden = false;
      } else {
        el.linkDlMp4.hidden = true;
      }
    } else {
      el.waVoiceBubble.hidden = true;
      el.stickerTapHint.textContent = 'Figurinha animada';
      el.resultAudioPlayer.removeAttribute('src');
      el.linkDlOgg.hidden = true;
      el.linkDlMp3.hidden = true;
      el.linkDlMp4.hidden = true;
      el.btnShareOnlyAudio.hidden = true;
    }

    // Smooth scroll to result on mobile screens
    if (window.innerWidth < 860) {
      el.resultPanel.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }
  }

  // Synchronized Sticker + Voice Note Playback in WhatsApp Chat Simulator
  function toggleResultAudioPlayback() {
    if (!state.currentResult || !state.currentResult.specs.hasAudio) return;
    if (el.resultAudioPlayer.paused) {
      // Pause editor video so sounds don't overlap
      el.videoMain.pause();
      el.videoBlur.pause();
      el.iconPlayState.textContent = '▶';
      // Restart animated WebP from frame 1 so animation & voice match!
      el.resultWebpImg.src = `${state.currentResult.webpUrl}?play=${Date.now()}`;
      el.resultAudioPlayer.currentTime = 0;
      el.resultAudioPlayer.play().catch(() => {});
    } else {
      el.resultAudioPlayer.pause();
    }
  }

  el.btnStickerTapPlay.addEventListener('click', toggleResultAudioPlayback);
  el.btnVoicePlay.addEventListener('click', toggleResultAudioPlayback);

  el.resultAudioPlayer.addEventListener('play', () => {
    el.voicePlayIcon.textContent = '❚❚';
  });

  el.resultAudioPlayer.addEventListener('pause', () => {
    el.voicePlayIcon.textContent = '▶';
  });

  el.resultAudioPlayer.addEventListener('ended', () => {
    el.voicePlayIcon.textContent = '▶';
    const bars = el.waWaveformBars.querySelectorAll('.wa-wave-bar');
    bars.forEach((b) => b.classList.remove('is-played'));
  });

  el.resultAudioPlayer.addEventListener('timeupdate', () => {
    const dur = el.resultAudioPlayer.duration || 1;
    const progress = el.resultAudioPlayer.currentTime / dur;
    const bars = el.waWaveformBars.querySelectorAll('.wa-wave-bar');
    const activeCount = Math.round(progress * bars.length);
    bars.forEach((b, idx) => {
      b.classList.toggle('is-played', idx < activeCount);
    });
  });

  // Web Share API (Mobile native share sheet -> WhatsApp / Sticker Maker)
  async function fetchAsFile(url, filename, mimeType) {
    const resp = await fetch(url);
    const blob = await resp.blob();
    return new File([blob], filename, { type: mimeType });
  }

  async function shareGeneratedFiles(mode = 'combo') {
    const res = state.currentResult;
    if (!res) return;
    clearError();

    try {
      const files = [];
      if (mode === 'combo' || mode === 'sticker') {
        files.push(await fetchAsFile(res.webpUrl, `${res.slug}.webp`, 'image/webp'));
      }
      if ((mode === 'combo' || mode === 'audio') && res.oggUrl) {
        files.push(await fetchAsFile(res.oggUrl, `${res.slug}-voz.ogg`, 'audio/ogg'));
      }

      if (navigator.canShare && files.length && navigator.canShare({ files })) {
        await navigator.share({
          files,
          title: res.title
        });
        return;
      }

      // Fallback when browser doesn't support multi-file Web Share (e.g., Desktop browser)
      if (mode === 'audio' && res.oggUrl) {
        el.linkDlOgg.click();
      } else if (mode === 'sticker') {
        el.linkDlWebp.click();
      } else {
        el.linkDlWebp.click();
        if (res.oggUrl) {
          setTimeout(() => el.linkDlOgg.click(), 350);
        }
      }
      announce('Arquivos baixados para envio no WhatsApp.');
    } catch (err) {
      if (err && err.name === 'AbortError') return;
      showError('Não foi possível abrir o compartilhamento direto; use os botões de download abaixo.');
    }
  }

  el.btnNativeShareCombo.addEventListener('click', () => shareGeneratedFiles('combo'));
  el.btnShareOnlySticker.addEventListener('click', () => shareGeneratedFiles('sticker'));
  el.btnShareOnlyAudio.addEventListener('click', () => shareGeneratedFiles('audio'));

  // STICKER PACK MANAGEMENT (.wastickers & .zip)
  function addResultToPack(result) {
    state.packStickers.unshift(result);
    if (state.packStickers.length > 30) {
      state.packStickers.length = 30;
    }
    updatePackBadge();
  }

  function updatePackBadge() {
    const count = state.packStickers.length;
    el.packCountBadge.textContent = String(count);
    el.btnExportWastickers.disabled = count === 0;
    el.btnExportZip.disabled = count === 0;
  }

  function renderPackList() {
    const count = state.packStickers.length;
    updatePackBadge();
    if (!count) {
      el.packEmptyState.hidden = false;
      el.packItemsList.hidden = true;
      el.packItemsList.innerHTML = '';
      return;
    }

    el.packEmptyState.hidden = true;
    el.packItemsList.hidden = false;
    el.packItemsList.innerHTML = '';

    state.packStickers.forEach((item) => {
      const li = document.createElement('li');
      li.className = 'pack-item-card';

      const img = document.createElement('img');
      img.src = item.webpUrl;
      img.alt = `Figurinha ${item.title}`;
      img.width = 88;
      img.height = 88;

      const caption = document.createElement('span');
      caption.className = 'pack-item-title';
      caption.textContent = `${item.title} (${item.specs.webpKb} KB)`;

      const removeBtn = document.createElement('button');
      removeBtn.type = 'button';
      removeBtn.className = 'pack-remove-btn';
      removeBtn.setAttribute('aria-label', `Remover ${item.title} do pacote`);
      removeBtn.textContent = '✕';
      removeBtn.addEventListener('click', () => {
        state.packStickers = state.packStickers.filter((s) => s.stickerId !== item.stickerId);
        renderPackList();
      });

      li.append(img, caption, removeBtn);
      el.packItemsList.appendChild(li);
    });
  }

  async function exportPack(format) {
    if (!state.packStickers.length) return;
    const btn = format === 'wastickers' ? el.btnExportWastickers : el.btnExportZip;
    btn.disabled = true;

    try {
      const resp = await fetch('/api/pack/export', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          stickerIds: state.packStickers.map((s) => s.stickerId),
          packName: el.inputPackName.value.trim() || 'Figurinhas com Áudio',
          packAuthor: el.inputPackAuthor.value.trim() || 'ZapSticker Som',
          format
        })
      });

      if (!resp.ok) {
        const errData = await resp.json().catch(() => ({}));
        throw new Error(errData.error || 'Falha ao exportar pacote.');
      }

      const blob = await resp.blob();
      const ext = format === 'wastickers' ? 'wastickers' : 'zip';
      const filename = `pacote-figurinhas.${ext}`;

      // On mobile, offer native share for .wastickers so Sticker Maker opens directly!
      if (format === 'wastickers' && navigator.canShare) {
        const packFile = new File([blob], filename, { type: 'application/octet-stream' });
        if (navigator.canShare({ files: [packFile] })) {
          await navigator.share({ files: [packFile], title: el.inputPackName.value.trim() }).catch(() => {});
          return;
        }
      }

      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = filename;
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 4000);
    } catch (err) {
      showError(err.message);
    } finally {
      updatePackBadge();
    }
  }

  el.btnExportWastickers.addEventListener('click', () => exportPack('wastickers'));
  el.btnExportZip.addEventListener('click', () => exportPack('zip'));
})();
