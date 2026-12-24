'use strict';

(() => {
  // Light-dismiss fallback for <dialog closedby="any">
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

  const MAX_CLIP_SEC = 9.5;
  const MIN_CLIP_SEC = 0.8;

  const bridge =
    window.AndroidStickerBridge &&
    typeof window.AndroidStickerBridge.isNativeApp === 'function' &&
    window.AndroidStickerBridge.isNativeApp()
      ? window.AndroidStickerBridge
      : null;

  function hapticTick() {
    if (bridge && typeof bridge.hapticTick === 'function') {
      try { bridge.hapticTick(); } catch (_e) {}
    }
  }

  function hapticSuccess() {
    if (bridge && typeof bridge.hapticSuccess === 'function') {
      try { bridge.hapticSuccess(); } catch (_e) {}
    }
  }

  function setNativeCanBack(val) {
    if (bridge && typeof bridge.setCanHandleBack === 'function') {
      try { bridge.setCanHandleBack(Boolean(val)); } catch (_e) {}
    }
  }

  const state = {
    view: 'home', // 'home' | 'editor' | 'result' | 'packs'
    duration: 4,
    width: 512,
    height: 512,
    hasAudio: true,
    originalName: 'Figurinha',
    hasCustomAudio: false,
    fitMode: 'cover',
    zoom: 1,
    panX: 0,
    panY: 0,
    speed: 1,
    shape: 'rounded',
    textStyle: 'meme',
    startTime: 0,
    endTime: 4,
    audioEnabled: true,
    activeTool: null,
    processing: false,
    micRecording: false,
    currentResult: null,
    packs: [],
    targetPackId: null,
    targetPackName: 'ZapSticker Som',
    createNewPackFlag: false,
    playingLocalKey: null,
    pendingRenamePackId: null,
    pendingDeleteAction: null,
    hintTimer: null
  };

  const el = {
    announcer: document.getElementById('live-announcer'),
    localPackAudio: document.getElementById('local-pack-audio'),

    headerRoot: document.getElementById('header-root'),
    headerSub: document.getElementById('header-sub'),
    waStatusChip: document.getElementById('wa-status-chip'),
    waStatusText: document.getElementById('wa-status-text'),
    btnHeaderBack: document.getElementById('btn-header-back'),
    subviewTitle: document.getElementById('subview-title'),
    btnHeaderPacks: document.getElementById('btn-header-packs'),

    errorBanner: document.getElementById('error-banner'),
    errorBannerText: document.getElementById('error-banner-text'),
    btnDismissError: document.getElementById('btn-dismiss-error'),

    viewHome: document.getElementById('view-home'),
    viewEditor: document.getElementById('view-editor'),
    viewResult: document.getElementById('view-result'),
    viewPacks: document.getElementById('view-packs'),

    btnPickVideo: document.getElementById('btn-pick-video'),
    btnRecordVideo: document.getElementById('btn-record-video'),
    btnLoadDemo: document.getElementById('btn-load-demo'),
    homeLoadingWrap: document.getElementById('home-loading-wrap'),
    homeLoadingLabel: document.getElementById('home-loading-label'),
    homeLoadingBar: document.getElementById('home-loading-bar'),

    recentSection: document.getElementById('recent-section'),
    recentScroller: document.getElementById('recent-scroller'),
    btnSeeAllPacks: document.getElementById('btn-see-all-packs'),

    editorForm: document.getElementById('editor-form'),
    stickerStage: document.getElementById('sticker-stage'),
    editorVideo: document.getElementById('editor-video'),
    previewTopText: document.getElementById('preview-top-text'),
    previewBottomText: document.getElementById('preview-bottom-text'),
    btnStageSound: document.getElementById('btn-stage-sound'),
    stageSoundLabel: document.getElementById('stage-sound-label'),
    stageZoomBadge: document.getElementById('stage-zoom-badge'),
    gestureHint: document.getElementById('gesture-hint'),

    zoomRow: document.getElementById('zoom-row'),
    rangeZoom: document.getElementById('range-zoom'),
    btnResetZoom: document.getElementById('btn-reset-zoom'),
    btnPreviewSlice: document.getElementById('btn-preview-slice'),
    previewSliceIcon: document.getElementById('preview-slice-icon'),
    previewSliceText: document.getElementById('preview-slice-text'),

    timelineTrack: document.getElementById('timeline-track'),
    trimFilmstripImg: document.getElementById('trim-filmstrip-img'),
    trimMaskLeft: document.getElementById('trim-mask-left'),
    trimMaskRight: document.getElementById('trim-mask-right'),
    trimPlayhead: document.getElementById('trim-playhead'),
    trimWindow: document.getElementById('trim-window'),
    trimHandleLeft: document.getElementById('trim-handle-left'),
    trimHandleRight: document.getElementById('trim-handle-right'),
    trimBody: document.getElementById('trim-body'),
    trimRangeLabel: document.getElementById('trim-range-label'),
    trimDurationPill: document.getElementById('trim-duration-pill'),

    toolChips: Array.from(document.querySelectorAll('.tool-chip')),
    drawerCaption: document.getElementById('drawer-caption'),
    drawerVoice: document.getElementById('drawer-voice'),
    drawerShape: document.getElementById('drawer-shape'),
    inputTopText: document.getElementById('input-top-text'),
    inputBottomText: document.getElementById('input-bottom-text'),
    btnRecordMic: document.getElementById('btn-record-mic'),
    micBtnLabel: document.getElementById('mic-btn-label'),
    btnPickAudio: document.getElementById('btn-pick-audio'),
    customAudioRow: document.getElementById('custom-audio-row'),
    customAudioLabel: document.getElementById('custom-audio-label'),
    btnClearAudio: document.getElementById('btn-clear-audio'),

    processCard: document.getElementById('process-card'),
    processStepLabel: document.getElementById('process-step-label'),
    processElapsed: document.getElementById('process-elapsed'),
    processPct: document.getElementById('process-pct'),
    processBar: document.getElementById('process-bar'),
    stagePills: Array.from(document.querySelectorAll('.stage-pill-item')),
    btnSubmitSticker: document.getElementById('btn-submit-sticker'),
    btnCancelEditor: document.getElementById('btn-cancel-editor'),

    btnPlayResult: document.getElementById('btn-play-result'),
    resultWebpImg: document.getElementById('result-webp-img'),
    resultSoundBadge: document.getElementById('result-sound-badge'),
    resultSoundLabel: document.getElementById('result-sound-label'),
    resultAudioEl: document.getElementById('result-audio-el'),
    resultSpecsLine: document.getElementById('result-specs-line'),
    destPackName: document.getElementById('dest-pack-name'),
    destPackCount: document.getElementById('dest-pack-count'),
    btnOpenPackPicker: document.getElementById('btn-open-pack-picker'),
    btnAddWhatsapp: document.getElementById('btn-add-whatsapp'),
    waFeedbackBox: document.getElementById('wa-feedback-box'),
    btnOpenWaApp: document.getElementById('btn-open-wa-app'),
    btnBackToEditor: document.getElementById('btn-back-to-editor'),
    btnCreateAnother: document.getElementById('btn-create-another'),

    packsSummaryText: document.getElementById('packs-summary-text'),
    packsFeedbackBox: document.getElementById('packs-feedback-box'),
    packsEmptyState: document.getElementById('packs-empty-state'),
    packsList: document.getElementById('packs-list'),
    btnEmptyGoCreate: document.getElementById('btn-empty-go-create'),

    bottomNav: document.getElementById('bottom-nav'),
    navTabs: Array.from(document.querySelectorAll('.nav-tab')),
    navPacksBadge: document.getElementById('nav-packs-badge'),

    dialogPackPicker: document.getElementById('dialog-pack-picker'),
    pickerExistingList: document.getElementById('picker-existing-list'),
    formNewPack: document.getElementById('form-new-pack'),
    inputNewPackName: document.getElementById('input-new-pack-name'),
    btnCancelPicker: document.getElementById('btn-cancel-picker'),

    dialogRenamePack: document.getElementById('dialog-rename-pack'),
    formRenamePack: document.getElementById('form-rename-pack'),
    inputRenamePack: document.getElementById('input-rename-pack'),
    btnCancelRename: document.getElementById('btn-cancel-rename'),

    dialogConfirmDelete: document.getElementById('dialog-confirm-delete'),
    confirmDeleteTitle: document.getElementById('confirm-delete-title'),
    confirmDeleteMsg: document.getElementById('confirm-delete-msg'),
    btnConfirmDeleteYes: document.getElementById('btn-confirm-delete-yes')
  };

  function clamp(v, min, max) {
    return Math.min(max, Math.max(min, v));
  }

  function announce(msg) {
    if (el.announcer) el.announcer.textContent = msg;
  }

  function showError(msg) {
    el.errorBannerText.textContent = msg;
    el.errorBanner.hidden = false;
  }

  function clearError() {
    el.errorBanner.hidden = true;
    el.errorBannerText.textContent = '';
  }

  el.btnDismissError.addEventListener('click', clearError);

  function stopLocalPackAudio() {
    el.localPackAudio.pause();
    state.playingLocalKey = null;
    document.querySelectorAll('.is-playing').forEach((node) => {
      if (node !== el.resultSoundBadge) node.classList.remove('is-playing');
    });
  }

  function anyDialogOpen() {
    return Boolean(
      el.dialogPackPicker.open ||
      el.dialogRenamePack.open ||
      el.dialogConfirmDelete.open
    );
  }

  function updateBackFlag() {
    setNativeCanBack(anyDialogOpen() || state.view !== 'home');
  }

  function switchView(viewName) {
    clearError();
    stopLocalPackAudio();
    if (el.packsFeedbackBox) {
      el.packsFeedbackBox.hidden = true;
      el.packsFeedbackBox.textContent = '';
      el.packsFeedbackBox.classList.remove('is-error');
    }
    state.view = viewName;

    el.viewHome.hidden = viewName !== 'home';
    el.viewEditor.hidden = viewName !== 'editor';
    el.viewResult.hidden = viewName !== 'result';
    el.viewPacks.hidden = viewName !== 'packs';

    const isRoot = viewName === 'home' || viewName === 'packs';
    document.body.classList.toggle('is-subview', !isRoot);
    el.headerRoot.hidden = !isRoot;
    el.headerSub.hidden = isRoot;
    el.bottomNav.hidden = !isRoot;

    el.navTabs.forEach((tab) => {
      const active = tab.dataset.nav === viewName;
      tab.classList.toggle('is-active', active);
      if (active) tab.setAttribute('aria-current', 'page');
      else tab.removeAttribute('aria-current');
    });

    if (viewName === 'editor') {
      el.subviewTitle.textContent = 'Ajustar figurinha';
      el.resultAudioEl.pause();
    } else if (viewName === 'result') {
      el.subviewTitle.textContent = 'Figurinha pronta';
      el.editorVideo.pause();
    } else {
      el.editorVideo.pause();
      el.resultAudioEl.pause();
      if (viewName === 'packs') {
        refreshPacksFromNative();
      }
    }

    window.scrollTo({ top: 0, behavior: 'instant' });
    updateBackFlag();
  }

  window.__handleAndroidBack = () => {
    if (el.dialogConfirmDelete.open) { el.dialogConfirmDelete.close(); return; }
    if (el.dialogRenamePack.open) { el.dialogRenamePack.close(); return; }
    if (el.dialogPackPicker.open) { el.dialogPackPicker.close(); return; }
    if (state.view === 'result') { switchView('editor'); return; }
    if (state.view === 'editor' || state.view === 'packs') { switchView('home'); }
  };

  [el.dialogPackPicker, el.dialogRenamePack, el.dialogConfirmDelete].forEach((dlg) => {
    dlg.addEventListener('close', () => {
      dlg.returnValue = '';
      updateBackFlag();
    });
  });

  // NAVIGATION
  el.navTabs.forEach((tab) => {
    tab.addEventListener('click', () => {
      hapticTick();
      switchView(tab.dataset.nav);
    });
  });
  el.btnHeaderBack.addEventListener('click', () => {
    hapticTick();
    if (state.view === 'result') switchView('editor');
    else switchView('home');
  });
  el.btnHeaderPacks.addEventListener('click', () => { hapticTick(); switchView('packs'); });
  el.btnSeeAllPacks.addEventListener('click', () => { hapticTick(); switchView('packs'); });
  el.btnEmptyGoCreate.addEventListener('click', () => { hapticTick(); switchView('home'); });
  el.btnCancelEditor.addEventListener('click', () => {
    hapticTick();
    el.editorVideo.pause();
    switchView('home');
  });
  el.btnCreateAnother.addEventListener('click', () => { hapticTick(); switchView('home'); });
  el.btnBackToEditor.addEventListener('click', () => {
    hapticTick();
    switchView('editor');
    playPreviewSlice();
  });

  // HOME NATIVE MEDIA PICKERS
  el.btnPickVideo.addEventListener('click', () => {
    hapticTick();
    clearError();
    if (bridge) bridge.pickVideo();
    else showError('Abra este app no Android para selecionar vídeos da galeria.');
  });

  el.btnRecordVideo.addEventListener('click', () => {
    hapticTick();
    clearError();
    if (bridge) bridge.recordVideo();
    else showError('Abra este app no Android para gravar vídeos.');
  });

  el.btnLoadDemo.addEventListener('click', () => {
    hapticTick();
    clearError();
    if (!bridge) {
      showError('Abra este app no Android para testar o exemplo offline.');
      return;
    }
    el.homeLoadingWrap.hidden = false;
    el.homeLoadingLabel.textContent = 'Abrindo exemplo offline...';
    el.homeLoadingBar.removeAttribute('value');
    bridge.loadDemoVideo();
  });

  window.__onLocalVideoReady = (info) => {
    el.homeLoadingWrap.hidden = true;
    if (!info || !info.ok) {
      showError((info && info.error) || 'Não foi possível ler o vídeo escolhido.');
      return;
    }

    state.duration = Math.max(0.4, Number(info.duration) || 4);
    state.width = Number(info.width) || 512;
    state.height = Number(info.height) || 512;
    state.hasAudio = Boolean(info.hasAudio);
    state.originalName = info.title || 'Figurinha';
    state.hasCustomAudio = false;

    resetEditorControls();
    switchView('editor');

    el.editorVideo.src = info.videoUrl;
    el.editorVideo.onloadedmetadata = () => playPreviewSlice();
    if (info.filmstripUrl) {
      el.trimFilmstripImg.src = info.filmstripUrl;
      el.trimFilmstripImg.hidden = false;
    } else {
      el.trimFilmstripImg.hidden = true;
    }
    updateStageTransform();
    renderTrimmerUI();
  };

  // APP STATUS & OFFLINE PACKS
  function refreshAppStatus() {
    if (!bridge) {
      el.waStatusText.textContent = '100% offline';
      return;
    }
    try {
      const info = JSON.parse(bridge.getAppStatusJson() || '{}');
      if (info.whatsappInstalled) {
        el.waStatusChip.classList.remove('is-missing');
        el.waStatusText.textContent = 'Offline · WA pronto';
      } else {
        el.waStatusChip.classList.add('is-missing');
        el.waStatusText.textContent = 'WA ausente';
      }
    } catch (_e) {}
  }

  function refreshPacksFromNative() {
    if (!bridge) {
      renderPacksUI();
      renderRecentStrip();
      updateDestinationLabel();
      return;
    }
    try {
      const raw = bridge.getPacksJson();
      const parsed = JSON.parse(raw || '[]');
      state.packs = Array.isArray(parsed) ? parsed : [];
    } catch (_e) {
      state.packs = [];
    }
    syncDefaultDestination();
    renderPacksUI();
    renderRecentStrip();
    updateDestinationLabel();
  }

  window.__onAndroidPacksUpdated = (packsArr) => {
    state.packs = Array.isArray(packsArr) ? packsArr : [];
    syncDefaultDestination();
    renderPacksUI();
    renderRecentStrip();
    updateDestinationLabel();
    refreshAppStatus();
  };

  function syncDefaultDestination() {
    if (state.createNewPackFlag) return;
    if (state.targetPackId) {
      const found = state.packs.find((p) => p.identifier === state.targetPackId || p.dirName === state.targetPackId);
      if (found) {
        state.targetPackId = found.identifier;
        state.targetPackName = found.name;
        return;
      }
    }
    const available = state.packs.find((p) => p.userCount < p.maxCount);
    if (available) {
      state.targetPackId = available.identifier;
      state.targetPackName = available.name;
    } else {
      state.targetPackId = null;
      state.targetPackName = 'ZapSticker Som';
    }
  }

  function totalSavedStickers() {
    return state.packs.reduce((sum, p) => sum + (p.userCount || 0), 0);
  }

  function renderRecentStrip() {
    const recent = [];
    for (const p of state.packs) {
      for (const s of p.stickers || []) {
        recent.push({ ...s, packId: p.identifier });
        if (recent.length >= 10) break;
      }
      if (recent.length >= 10) break;
    }

    const total = totalSavedStickers();
    el.navPacksBadge.textContent = String(total);
    el.navPacksBadge.hidden = total === 0;

    if (!recent.length) {
      el.recentSection.hidden = true;
      el.recentScroller.innerHTML = '';
      return;
    }

    el.recentSection.hidden = false;
    el.recentScroller.innerHTML = '';
    recent.forEach((st) => {
      const key = `${st.packId}/${st.imageFileName}`;
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'recent-tile';
      if (state.playingLocalKey === key) btn.classList.add('is-playing');
      btn.setAttribute('aria-label', st.hasAudio ? `Ouvir ${st.title}` : st.title);

      const img = document.createElement('img');
      img.src = st.imageUrl;
      img.alt = st.title || 'Figurinha';
      img.width = 74;
      img.height = 74;

      const tag = document.createElement('span');
      tag.className = 'recent-tile-tag';
      tag.textContent = st.hasAudio ? '♪ Com som' : 'Animada';

      btn.append(img, tag);
      btn.addEventListener('click', () => playLocalSticker(st, key, btn));
      el.recentScroller.appendChild(btn);
    });
  }

  function playLocalSticker(st, key, cardEl) {
    hapticTick();
    if (!st.hasAudio || !st.soundUrl) return;
    if (state.playingLocalKey === key && !el.localPackAudio.paused) {
      stopLocalPackAudio();
      return;
    }
    stopLocalPackAudio();
    state.playingLocalKey = key;
    if (cardEl) cardEl.classList.add('is-playing');
    el.localPackAudio.src = st.soundUrl;
    el.localPackAudio.currentTime = 0;
    el.localPackAudio.play().catch(() => stopLocalPackAudio());
  }

  el.localPackAudio.addEventListener('ended', stopLocalPackAudio);

  function renderPacksUI() {
    const packCount = state.packs.length;
    const stkCount = totalSavedStickers();
    el.packsSummaryText.textContent = `${packCount} ${packCount === 1 ? 'pack' : 'packs'} · ${stkCount} ${stkCount === 1 ? 'figurinha salva' : 'figurinhas salvas'} no celular`;
    el.navPacksBadge.textContent = String(stkCount);
    el.navPacksBadge.hidden = stkCount === 0;

    if (!packCount) {
      el.packsEmptyState.hidden = false;
      el.packsList.innerHTML = '';
      return;
    }

    el.packsEmptyState.hidden = true;
    el.packsList.innerHTML = '';

    state.packs.forEach((pack) => {
      const card = document.createElement('article');
      card.className = 'pack-card';

      const top = document.createElement('div');
      top.className = 'pack-card-top';

      const tray = document.createElement('img');
      tray.className = 'pack-tray-img';
      tray.src = pack.trayUrl;
      tray.alt = `Ícone do pack ${pack.name}`;
      tray.width = 46;
      tray.height = 46;

      const info = document.createElement('div');
      info.className = 'pack-info';

      const nameRow = document.createElement('div');
      nameRow.className = 'pack-name-row';
      const title = document.createElement('h2');
      title.className = 'pack-name';
      title.textContent = pack.name;
      nameRow.appendChild(title);

      const subRow = document.createElement('div');
      subRow.className = 'pack-sub-row';
      const countSpan = document.createElement('span');
      countSpan.className = 'tabular';
      countSpan.textContent = `${pack.userCount}/${pack.maxCount}`;
      const badge = document.createElement('span');
      badge.className = `pack-badge${pack.whitelisted ? ' is-added' : ''}`;
      badge.textContent = pack.whitelisted ? 'No WhatsApp' : 'Pronto p/ enviar';
      subRow.append(countSpan, badge);
      info.append(nameRow, subRow);

      const renameBtn = document.createElement('button');
      renameBtn.type = 'button';
      renameBtn.className = 'icon-btn sm';
      renameBtn.setAttribute('aria-label', `Renomear ${pack.name}`);
      renameBtn.innerHTML = '<svg aria-hidden="true" viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 20h9"/><path d="M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4Z"/></svg>';
      renameBtn.addEventListener('click', () => openRenameDialog(pack));

      top.append(tray, info, renameBtn);

      const grid = document.createElement('div');
      grid.className = 'sticker-grid';
      (pack.stickers || []).forEach((st) => {
        const key = `${pack.identifier}/${st.imageFileName}`;
        const tile = document.createElement('div');
        tile.className = 'sticker-tile';
        if (state.playingLocalKey === key) tile.classList.add('is-playing');

        const playBtn = document.createElement('button');
        playBtn.type = 'button';
        playBtn.className = 'sticker-play-btn';
        playBtn.setAttribute('aria-label', st.hasAudio ? `Ouvir ${st.title}` : st.title);

        const img = document.createElement('img');
        img.src = st.imageUrl;
        img.alt = st.title || 'Figurinha';
        img.width = 76;
        img.height = 76;

        const tag = document.createElement('span');
        tag.className = 'tile-sound-tag';
        tag.textContent = st.hasAudio ? '♪ Com som' : 'Animada';
        playBtn.append(img, tag);
        playBtn.addEventListener('click', () => playLocalSticker(st, key, tile));

        const delBtn = document.createElement('button');
        delBtn.type = 'button';
        delBtn.className = 'tile-del-btn';
        delBtn.setAttribute('aria-label', 'Remover figurinha');
        delBtn.textContent = '✕';
        delBtn.addEventListener('click', () => {
          openConfirmDelete(
            'Remover figurinha?',
            'Esta figurinha será apagada deste pack no celular.',
            () => {
              if (bridge) bridge.deleteSticker(pack.identifier, st.imageFileName);
            }
          );
        });

        tile.append(playBtn, delBtn);
        grid.appendChild(tile);
      });

      const actions = document.createElement('div');
      actions.className = 'pack-footer-actions';

      // Always allow pushing/refreshing the same pack in-place without duplicating
      const pushBtn = document.createElement('button');
      pushBtn.type = 'button';
      pushBtn.className = 'btn-primary flex-1';
      pushBtn.textContent = pack.whitelisted ? 'Atualizar no WhatsApp' : 'Enviar ao WhatsApp';
      pushBtn.addEventListener('click', () => {
        hapticTick();
        if (bridge) bridge.pushPackToWhatsApp(pack.identifier);
      });

      const openBtn = document.createElement('button');
      openBtn.type = 'button';
      openBtn.className = 'btn-secondary compact';
      openBtn.textContent = 'Abrir';
      openBtn.addEventListener('click', () => {
        hapticTick();
        if (bridge) bridge.openWhatsApp();
      });

      const delPackBtn = document.createElement('button');
      delPackBtn.type = 'button';
      delPackBtn.className = 'icon-btn';
      delPackBtn.setAttribute('aria-label', `Apagar pack ${pack.name}`);
      delPackBtn.innerHTML = '<svg aria-hidden="true" viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 6h18"/><path d="M8 6V4h8v2"/><path d="M19 6l-1 14H6L5 6"/></svg>';
      delPackBtn.addEventListener('click', () => {
        openConfirmDelete(
          `Apagar "${pack.name}"?`,
          'Todas as figurinhas salvas neste pack serão removidas do aplicativo.',
          () => {
            if (bridge) bridge.deletePack(pack.identifier);
          }
        );
      });

      actions.append(pushBtn, ...(pack.whitelisted ? [openBtn] : []), delPackBtn);
      card.append(top, grid, actions);
      el.packsList.appendChild(card);
    });
  }

  // EDITOR CONTROLS
  function resetEditorControls() {
    state.fitMode = 'cover';
    state.zoom = 1;
    state.panX = 0;
    state.panY = 0;
    state.speed = 1;
    state.shape = 'rounded';
    state.textStyle = 'meme';
    state.startTime = 0;
    state.endTime = Math.min(state.duration, MAX_CLIP_SEC);
    state.audioEnabled = state.hasAudio;
    state.processing = false;

    const rFit = document.querySelector('input[name="fitMode"][value="cover"]');
    if (rFit) rFit.checked = true;
    const rSpeed = document.querySelector('input[name="speed"][value="1"]');
    if (rSpeed) rSpeed.checked = true;
    const rVoice = document.querySelector('input[name="voiceEffect"][value="normal"]');
    if (rVoice) rVoice.checked = true;
    const rShape = document.querySelector('input[name="shape"][value="rounded"]');
    if (rShape) rShape.checked = true;
    const rText = document.querySelector('input[name="textStyle"][value="meme"]');
    if (rText) rText.checked = true;

    el.rangeZoom.value = '1';
    el.inputTopText.value = '';
    el.inputBottomText.value = '';
    el.previewTopText.textContent = '';
    el.previewBottomText.textContent = '';
    el.previewTopText.className = 'live-caption style-meme';
    el.previewBottomText.className = 'live-caption style-meme';
    el.customAudioRow.hidden = true;
    el.processCard.hidden = true;
    el.btnSubmitSticker.disabled = false;
    updateSubmitLabel();
    updateSoundUI();
    closeAllToolDrawers();
    showGestureHintBriefly();
  }

  function showGestureHintBriefly() {
    el.gestureHint.classList.remove('is-faded');
    clearTimeout(state.hintTimer);
    state.hintTimer = setTimeout(() => el.gestureHint.classList.add('is-faded'), 3200);
  }

  function updateSubmitLabel() {
    if (state.processing) return;
    el.btnSubmitSticker.textContent = (state.audioEnabled && (state.hasAudio || state.hasCustomAudio))
      ? 'Criar figurinha com som'
      : 'Criar figurinha animada';
  }

  function updateSoundUI() {
    const active = state.audioEnabled && (state.hasAudio || state.hasCustomAudio);
    el.btnStageSound.setAttribute('aria-pressed', String(active));
    el.stageSoundLabel.textContent = active ? 'Com som' : 'Sem som';
    el.editorVideo.muted = !active;
    updateSubmitLabel();
  }

  el.btnStageSound.addEventListener('click', () => {
    hapticTick();
    state.audioEnabled = !state.audioEnabled;
    updateSoundUI();
  });

  function setSlicePlayingUi(playing) {
    el.previewSliceIcon.textContent = playing ? '❚❚' : '▶';
    el.previewSliceText.textContent = playing ? 'Pausar' : 'Ver o trecho';
  }

  function playPreviewSlice() {
    el.editorVideo.muted = !state.audioEnabled;
    el.editorVideo.playbackRate = state.speed;
    try { el.editorVideo.currentTime = state.startTime; } catch (_e) {}
    el.editorVideo.play().then(() => setSlicePlayingUi(true)).catch(() => setSlicePlayingUi(false));
  }

  el.btnPreviewSlice.addEventListener('click', () => {
    hapticTick();
    if (el.editorVideo.paused) playPreviewSlice();
    else {
      el.editorVideo.pause();
      setSlicePlayingUi(false);
    }
  });

  el.editorVideo.addEventListener('timeupdate', () => {
    const total = Math.max(0.2, state.duration);
    const cur = el.editorVideo.currentTime;
    if (cur >= state.endTime || cur < state.startTime - 0.15) {
      el.editorVideo.currentTime = state.startTime;
      if (!el.editorVideo.paused) el.editorVideo.play().catch(() => {});
    }
    const pct = clamp((el.editorVideo.currentTime / total) * 100, 0, 100);
    el.trimPlayhead.style.insetInlineStart = `${pct.toFixed(2)}%`;
  });

  el.editorVideo.addEventListener('pause', () => setSlicePlayingUi(false));
  el.editorVideo.addEventListener('play', () => setSlicePlayingUi(true));

  function updateStageTransform() {
    const isCover = state.fitMode === 'cover';
    el.stickerStage.classList.toggle('is-cover', isCover);
    el.stickerStage.classList.toggle('is-contain', !isCover);
    el.stickerStage.classList.remove('shape-rounded', 'shape-square', 'shape-border', 'shape-circle');
    el.stickerStage.classList.add(isCover ? `shape-${state.shape}` : 'shape-square');

    el.zoomRow.hidden = !isCover;
    const fmtZoom = `${state.zoom.toFixed(1).replace('.', ',')}×`;
    el.btnResetZoom.textContent = fmtZoom;
    el.stageZoomBadge.textContent = fmtZoom;
    el.stageZoomBadge.hidden = !isCover || state.zoom <= 1.02;

    if (isCover) {
      const vw = state.width || 512;
      const vh = state.height || 512;
      const aspect = vw / vh;
      const scaledShort = 512 * state.zoom;
      const scaledW = aspect >= 1 ? scaledShort * aspect : scaledShort;
      const scaledH = aspect >= 1 ? scaledShort : scaledShort / aspect;
      const maxX = Math.max(0, ((scaledW - 512) / 2 / 512) * 100);
      const maxY = Math.max(0, ((scaledH - 512) / 2 / 512) * 100);
      el.editorVideo.style.transform = `translate(${(-state.panX * maxX).toFixed(2)}%, ${(-state.panY * maxY).toFixed(2)}%) scale(${state.zoom})`;
    } else {
      el.editorVideo.style.transform = 'none';
    }
  }

  const activePointers = new Map();
  let gestureBase = null;

  function initGesture() {
    const pts = Array.from(activePointers.values());
    const size = el.stickerStage.clientWidth || 300;
    if (pts.length === 1) {
      gestureBase = { mode: 'pan', x: pts[0].x, y: pts[0].y, panX: state.panX, panY: state.panY, size };
    } else if (pts.length >= 2) {
      const d = Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y);
      gestureBase = {
        mode: 'pinch',
        dist: Math.max(20, d),
        midX: (pts[0].x + pts[1].x) / 2,
        midY: (pts[0].y + pts[1].y) / 2,
        zoom: state.zoom,
        panX: state.panX,
        panY: state.panY,
        size
      };
    } else {
      gestureBase = null;
    }
  }

  el.stickerStage.addEventListener('pointerdown', (e) => {
    if (state.fitMode !== 'cover' || e.target.closest('button')) return;
    el.stickerStage.setPointerCapture(e.pointerId);
    activePointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    el.stickerStage.classList.add('is-dragging');
    el.gestureHint.classList.add('is-faded');
    initGesture();
  });

  el.stickerStage.addEventListener('pointermove', (e) => {
    if (!activePointers.has(e.pointerId) || !gestureBase) return;
    activePointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    const pts = Array.from(activePointers.values());
    if (pts.length === 1 && gestureBase.mode === 'pan') {
      state.panX = clamp(gestureBase.panX - (pts[0].x - gestureBase.x) / (gestureBase.size * 0.44), -1, 1);
      state.panY = clamp(gestureBase.panY - (pts[0].y - gestureBase.y) / (gestureBase.size * 0.44), -1, 1);
      updateStageTransform();
    } else if (pts.length >= 2 && gestureBase.mode === 'pinch') {
      const d = Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y);
      state.zoom = clamp(Number((gestureBase.zoom * (d / gestureBase.dist)).toFixed(2)), 1, 3);
      el.rangeZoom.value = String(state.zoom);
      const mx = (pts[0].x + pts[1].x) / 2;
      const my = (pts[0].y + pts[1].y) / 2;
      state.panX = clamp(gestureBase.panX - (mx - gestureBase.midX) / (gestureBase.size * 0.44), -1, 1);
      state.panY = clamp(gestureBase.panY - (my - gestureBase.midY) / (gestureBase.size * 0.44), -1, 1);
      updateStageTransform();
    }
  });

  ['pointerup', 'pointercancel'].forEach((evt) => {
    el.stickerStage.addEventListener(evt, (e) => {
      activePointers.delete(e.pointerId);
      if (activePointers.size === 0) el.stickerStage.classList.remove('is-dragging');
      initGesture();
    });
  });

  document.querySelectorAll('input[name="fitMode"]').forEach((r) => {
    r.addEventListener('change', () => { hapticTick(); state.fitMode = r.value; updateStageTransform(); });
  });
  el.rangeZoom.addEventListener('input', () => { state.zoom = Number(el.rangeZoom.value) || 1; updateStageTransform(); });
  el.btnResetZoom.addEventListener('click', () => {
    hapticTick();
    state.zoom = 1; state.panX = 0; state.panY = 0;
    el.rangeZoom.value = '1';
    updateStageTransform();
  });
  document.querySelectorAll('input[name="speed"]').forEach((r) => {
    r.addEventListener('change', () => {
      hapticTick();
      state.speed = Number(r.value) || 1;
      el.editorVideo.playbackRate = state.speed;
      const maxSpan = getMaxSourceSlice();
      if (state.endTime - state.startTime > maxSpan) {
        state.endTime = Math.min(state.duration, state.startTime + maxSpan);
      }
      renderTrimmerUI();
    });
  });
  document.querySelectorAll('input[name="shape"]').forEach((r) => {
    r.addEventListener('change', () => { hapticTick(); state.shape = r.value; updateStageTransform(); });
  });
  document.querySelectorAll('input[name="textStyle"]').forEach((r) => {
    r.addEventListener('change', () => {
      hapticTick();
      state.textStyle = r.value;
      el.previewTopText.className = `live-caption style-${state.textStyle}`;
      el.previewBottomText.className = `live-caption style-${state.textStyle}`;
    });
  });
  el.inputTopText.addEventListener('input', () => { el.previewTopText.textContent = el.inputTopText.value.trim(); });
  el.inputBottomText.addEventListener('input', () => { el.previewBottomText.textContent = el.inputBottomText.value.trim(); });

  function closeAllToolDrawers() {
    state.activeTool = null;
    el.toolChips.forEach((c) => c.setAttribute('aria-selected', 'false'));
    el.drawerCaption.hidden = true;
    el.drawerVoice.hidden = true;
    el.drawerShape.hidden = true;
  }

  el.toolChips.forEach((chip) => {
    chip.addEventListener('click', () => {
      hapticTick();
      const tool = chip.dataset.tool;
      if (state.activeTool === tool) { closeAllToolDrawers(); return; }
      closeAllToolDrawers();
      state.activeTool = tool;
      chip.setAttribute('aria-selected', 'true');
      el.drawerCaption.hidden = tool !== 'caption';
      el.drawerVoice.hidden = tool !== 'voice';
      el.drawerShape.hidden = tool !== 'shape';
    });
  });

  // TRIMMER
  function getMaxSourceSlice() {
    return Math.min(state.duration, Number((MAX_CLIP_SEC * state.speed).toFixed(2)));
  }

  function formatClock(sec) {
    const s = Math.max(0, Math.round(sec));
    return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
  }

  function renderTrimmerUI() {
    const total = Math.max(0.2, state.duration);
    const leftPct = clamp((state.startTime / total) * 100, 0, 96);
    const widthPct = clamp(((state.endTime - state.startTime) / total) * 100, 4, 100 - leftPct);
    const rightPct = clamp(100 - leftPct - widthPct, 0, 96);

    el.trimWindow.style.insetInlineStart = `${leftPct.toFixed(2)}%`;
    el.trimWindow.style.inlineSize = `${widthPct.toFixed(2)}%`;
    el.trimMaskLeft.style.inlineSize = `${leftPct.toFixed(2)}%`;
    el.trimMaskRight.style.inlineSize = `${rightPct.toFixed(2)}%`;

    const outSec = (state.endTime - state.startTime) / state.speed;
    el.trimRangeLabel.textContent = `${formatClock(state.startTime)} → ${formatClock(state.endTime)}`;
    el.trimDurationPill.textContent = `${outSec.toFixed(1).replace('.', ',')} s`;
  }

  let trimDrag = null;
  function beginTrim(e, role) {
    e.stopPropagation();
    e.currentTarget.setPointerCapture(e.pointerId);
    trimDrag = { role, startX: e.clientX, trackW: el.timelineTrack.clientWidth || 300, initStart: state.startTime, initEnd: state.endTime };
  }
  function moveTrim(e) {
    if (!trimDrag) return;
    const total = state.duration;
    const maxSpan = getMaxSourceSlice();
    const minSpan = Math.min(MIN_CLIP_SEC, total);
    const delta = ((e.clientX - trimDrag.startX) / trimDrag.trackW) * total;
    if (trimDrag.role === 'move') {
      const span = trimDrag.initEnd - trimDrag.initStart;
      const ns = clamp(trimDrag.initStart + delta, 0, Math.max(0, total - span));
      state.startTime = Number(ns.toFixed(2));
      state.endTime = Number((ns + span).toFixed(2));
      try { el.editorVideo.currentTime = state.startTime; } catch (_e) {}
    } else if (trimDrag.role === 'left') {
      state.startTime = Number(clamp(trimDrag.initStart + delta, Math.max(0, trimDrag.initEnd - maxSpan), Math.max(0, trimDrag.initEnd - minSpan)).toFixed(2));
      try { el.editorVideo.currentTime = state.startTime; } catch (_e) {}
    } else {
      state.endTime = Number(clamp(trimDrag.initEnd + delta, Math.min(total, trimDrag.initStart + minSpan), Math.min(total, trimDrag.initStart + maxSpan)).toFixed(2));
    }
    renderTrimmerUI();
  }
  function endTrim() {
    if (!trimDrag) return;
    trimDrag = null;
    playPreviewSlice();
  }

  el.trimBody.addEventListener('pointerdown', (e) => beginTrim(e, 'move'));
  el.trimHandleLeft.addEventListener('pointerdown', (e) => beginTrim(e, 'left'));
  el.trimHandleRight.addEventListener('pointerdown', (e) => beginTrim(e, 'right'));
  [el.trimBody, el.trimHandleLeft, el.trimHandleRight].forEach((n) => {
    n.addEventListener('pointermove', moveTrim);
    n.addEventListener('pointerup', endTrim);
    n.addEventListener('pointercancel', endTrim);
  });

  // NATIVE AUDIO PICKER & MIC RECORDING
  el.btnPickAudio.addEventListener('click', () => {
    hapticTick();
    clearError();
    if (bridge) bridge.pickAudio();
  });

  el.btnClearAudio.addEventListener('click', () => {
    hapticTick();
    state.hasCustomAudio = false;
    el.customAudioRow.hidden = true;
    if (bridge) bridge.clearCustomAudio();
    updateSoundUI();
  });

  el.btnRecordMic.addEventListener('click', () => {
    hapticTick();
    clearError();
    if (!bridge) return;
    if (state.micRecording) bridge.stopMicRecording();
    else bridge.startMicRecording();
  });

  window.__onMicState = (info) => {
    state.micRecording = Boolean(info && info.recording);
    el.btnRecordMic.classList.toggle('is-recording', state.micRecording);
    el.micBtnLabel.textContent = state.micRecording ? '⏹ Parar' : '🎙️ Gravar voz';
    if (info && info.error) showError(info.error);
  };

  window.__onLocalAudioReady = (info) => {
    if (!info || !info.ok) {
      showError((info && info.error) || 'Falha ao carregar áudio.');
      return;
    }
    state.hasCustomAudio = true;
    state.audioEnabled = true;
    el.customAudioLabel.textContent = info.name || 'Áudio aplicado ✓';
    el.customAudioRow.hidden = false;
    updateSoundUI();
    hapticSuccess();
  };

  // 100% LOCAL STICKER PROCESSING
  function renderProgress({ percent = 0, stepIndex = 1, stepLabel = 'Processando...', elapsedSec = 0 }) {
    const pct = clamp(Math.round(percent), 0, 100);
    el.processCard.hidden = false;
    el.btnSubmitSticker.disabled = true;
    el.btnSubmitSticker.textContent = `Criando no celular (${pct}%)...`;
    el.processBar.value = pct;
    el.processPct.textContent = `${pct}%`;
    el.processStepLabel.textContent = stepLabel;
    el.processElapsed.textContent = `${Number(elapsedSec || 0).toFixed(1).replace('.', ',')} s`;
    el.stagePills.forEach((p) => {
      const i = Number(p.dataset.stage) || 1;
      p.classList.toggle('is-done', i < stepIndex || pct >= 100);
      p.classList.toggle('is-active', i === stepIndex && pct < 100);
    });
  }

  window.__onLocalJobProgress = (p) => renderProgress(p);

  window.__onLocalJobDone = (res) => {
    state.processing = false;
    el.processCard.hidden = true;
    el.btnSubmitSticker.disabled = false;
    updateSubmitLabel();
    hapticSuccess();
    showResultScreen(res);
    announce('Figurinha pronta!');
  };

  window.__onLocalJobError = (err) => {
    state.processing = false;
    el.processCard.hidden = true;
    el.btnSubmitSticker.disabled = false;
    updateSubmitLabel();
    showError((err && err.error) || 'Erro ao criar figurinha no celular.');
  };

  el.editorForm.addEventListener('submit', (e) => {
    e.preventDefault();
    if (state.processing) return;
    if (!bridge) {
      showError('Abra este app no celular Android para processar offline.');
      return;
    }
    clearError();
    hapticTick();
    el.editorVideo.pause();
    state.processing = true;

    renderProgress({ percent: 2, stepIndex: 1, stepLabel: 'Etapa 1/4 · Iniciando no celular...', elapsedSec: 0 });
    const voiceEffect = (document.querySelector('input[name="voiceEffect"]:checked') || {}).value || 'normal';
    const payload = {
      startTime: state.startTime,
      duration: Math.max(0.5, Number((state.endTime - state.startTime).toFixed(2))),
      fitMode: state.fitMode,
      zoom: state.zoom,
      panX: state.panX,
      panY: state.panY,
      shape: state.shape,
      topText: el.inputTopText.value.trim(),
      bottomText: el.inputBottomText.value.trim(),
      textStyle: state.textStyle,
      speed: state.speed,
      audioEnabled: state.audioEnabled,
      voiceEffect,
      stickerTitle: state.originalName || 'Figurinha'
    };
    bridge.startLocalStickerJob(JSON.stringify(payload));
  });

  // RESULT SCREEN
  function updateDestinationLabel() {
    if (state.createNewPackFlag) {
      el.destPackName.textContent = state.targetPackName || 'Novo pack';
      el.destPackCount.textContent = 'Novo pack · 0/30';
      return;
    }
    const found = state.packs.find((p) => p.identifier === state.targetPackId || p.dirName === state.targetPackId);
    if (found) {
      el.destPackName.textContent = found.name;
      el.destPackCount.textContent = `${found.userCount}/${found.maxCount} figurinhas${found.whitelisted ? ' · Substitui no mesmo pack' : ''}`;
    } else {
      el.destPackName.textContent = state.targetPackName || 'ZapSticker Som';
      el.destPackCount.textContent = 'Primeiro pack · 0/30';
    }
  }

  function showResultScreen(res) {
    state.currentResult = res;
    switchView('result');
    updateDestinationLabel();

    el.waFeedbackBox.hidden = true;
    el.waFeedbackBox.textContent = '';
    el.waFeedbackBox.classList.remove('is-error');
    el.btnOpenWaApp.hidden = true;
    el.btnAddWhatsapp.disabled = false;
    const found = state.packs.find((p) => p.identifier === state.targetPackId || p.dirName === state.targetPackId);
    el.btnAddWhatsapp.textContent = (!state.createNewPackFlag && found && found.whitelisted)
      ? 'Atualizar pack no WhatsApp'
      : 'Adicionar ao WhatsApp';

    el.resultWebpImg.src = res.webpUrl;
    const s = res.specs || {};
    const durStr = `${Number(s.durationSec || 0).toFixed(1).replace('.', ',')} s`;
    if (s.hasAudio && res.soundUrl) {
      el.resultAudioEl.src = res.soundUrl;
      el.resultSoundBadge.hidden = false;
      el.resultSoundBadge.classList.remove('is-playing');
      el.resultSoundLabel.textContent = 'Toque p/ ouvir';
      el.resultSpecsLine.textContent = `512×512 · ${durStr} · ${s.webpKb} KB · M4A ✓`;
    } else {
      el.resultAudioEl.removeAttribute('src');
      el.resultSoundBadge.hidden = true;
      el.resultSpecsLine.textContent = `512×512 · ${durStr} · ${s.webpKb} KB · Animada ✓`;
    }
  }

  el.btnPlayResult.addEventListener('click', () => {
    const res = state.currentResult;
    if (!res || !res.specs || !res.specs.hasAudio) return;
    hapticTick();
    if (el.resultAudioEl.paused) {
      const base = res.webpUrl.split('?')[0];
      el.resultWebpImg.src = `${base}?play=${Date.now()}`;
      el.resultAudioEl.currentTime = 0;
      el.resultAudioEl.play().catch(() => {});
    } else {
      el.resultAudioEl.pause();
    }
  });

  el.resultAudioEl.addEventListener('play', () => {
    el.resultSoundBadge.classList.add('is-playing');
    el.resultSoundLabel.textContent = 'Tocando';
  });
  const resetResultBadge = () => {
    el.resultSoundBadge.classList.remove('is-playing');
    el.resultSoundLabel.textContent = 'Toque p/ ouvir';
  };
  el.resultAudioEl.addEventListener('pause', resetResultBadge);
  el.resultAudioEl.addEventListener('ended', resetResultBadge);

  el.btnAddWhatsapp.addEventListener('click', () => {
    const res = state.currentResult;
    if (!res || !bridge) return;
    hapticTick();

    el.btnAddWhatsapp.disabled = true;
    el.btnAddWhatsapp.textContent = 'Abrindo WhatsApp...';
    el.waFeedbackBox.hidden = true;

    const payload = {
      title: res.title || 'Figurinha animada',
      targetPackId: state.createNewPackFlag ? null : state.targetPackId,
      packName: state.targetPackName || 'ZapSticker Som',
      createNewPack: Boolean(state.createNewPackFlag),
      hasAudio: Boolean(res.specs && res.specs.hasAudio)
    };
    bridge.addDraftStickerToWhatsApp(JSON.stringify(payload));
  });

  el.btnOpenWaApp.addEventListener('click', () => {
    hapticTick();
    if (bridge) bridge.openWhatsApp();
  });

  window.__onAndroidStickerResult = (payload) => {
    el.btnAddWhatsapp.disabled = false;
    el.btnAddWhatsapp.textContent = 'Atualizar pack no WhatsApp';
    if (!payload) return;

    if (payload.ok) {
      state.createNewPackFlag = false;
      if (payload.packId) {
        state.targetPackId = payload.packId;
        state.targetPackName = payload.packName || state.targetPackName;
      }
      hapticSuccess();
      const msg = payload.message || 'Pack adicionado ao WhatsApp!';
      el.waFeedbackBox.textContent = msg;
      el.waFeedbackBox.classList.remove('is-error');
      el.waFeedbackBox.hidden = false;
      el.btnOpenWaApp.hidden = false;
      if (state.view === 'packs' && el.packsFeedbackBox) {
        el.packsFeedbackBox.textContent = msg;
        el.packsFeedbackBox.classList.remove('is-error');
        el.packsFeedbackBox.hidden = false;
      }
      updateDestinationLabel();
    } else {
      const errMsg = payload.error || 'Não foi possível adicionar ao WhatsApp.';
      el.waFeedbackBox.textContent = errMsg;
      el.waFeedbackBox.classList.add('is-error');
      el.waFeedbackBox.hidden = false;
      el.btnOpenWaApp.hidden = true;
      if (state.view === 'packs' && el.packsFeedbackBox) {
        el.packsFeedbackBox.textContent = errMsg;
        el.packsFeedbackBox.classList.add('is-error');
        el.packsFeedbackBox.hidden = false;
      }
    }
  };

  // DIALOGS
  el.btnOpenPackPicker.addEventListener('click', () => {
    hapticTick();
    el.pickerExistingList.innerHTML = '';
    state.packs.forEach((p) => {
      if (p.userCount >= p.maxCount) return;
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = `picker-item${!state.createNewPackFlag && state.targetPackId === p.identifier ? ' is-selected' : ''}`;
      const strong = document.createElement('strong');
      strong.textContent = p.name;
      const count = document.createElement('span');
      count.className = 'tabular';
      count.textContent = `${p.userCount}/${p.maxCount}`;
      btn.append(strong, count);
      btn.addEventListener('click', () => {
        state.targetPackId = p.identifier;
        state.targetPackName = p.name;
        state.createNewPackFlag = false;
        updateDestinationLabel();
        el.dialogPackPicker.close();
      });
      el.pickerExistingList.appendChild(btn);
    });
    el.inputNewPackName.value = '';
    el.dialogPackPicker.showModal();
    updateBackFlag();
  });

  el.btnCancelPicker.addEventListener('click', () => el.dialogPackPicker.close());

  el.formNewPack.addEventListener('submit', (e) => {
    e.preventDefault();
    const name = el.inputNewPackName.value.trim() || `Pack #${state.packs.length + 1}`;
    state.targetPackId = null;
    state.targetPackName = name;
    state.createNewPackFlag = true;
    updateDestinationLabel();
    el.btnAddWhatsapp.textContent = 'Adicionar ao WhatsApp';
    el.dialogPackPicker.close();
  });

  function openRenameDialog(pack) {
    state.pendingRenamePackId = pack.identifier;
    el.inputRenamePack.value = pack.name;
    el.dialogRenamePack.showModal();
    updateBackFlag();
  }
  el.btnCancelRename.addEventListener('click', () => el.dialogRenamePack.close());
  el.formRenamePack.addEventListener('submit', (e) => {
    e.preventDefault();
    const newName = el.inputRenamePack.value.trim();
    if (newName && state.pendingRenamePackId && bridge) {
      bridge.renamePack(state.pendingRenamePackId, newName);
    }
    el.dialogRenamePack.close();
  });

  function openConfirmDelete(title, msg, onConfirm) {
    state.pendingDeleteAction = onConfirm;
    el.confirmDeleteTitle.textContent = title;
    el.confirmDeleteMsg.textContent = msg;
    el.dialogConfirmDelete.showModal();
    updateBackFlag();
  }
  el.btnConfirmDeleteYes.addEventListener('click', () => {
    const fn = state.pendingDeleteAction;
    state.pendingDeleteAction = null;
    el.dialogConfirmDelete.close();
    if (typeof fn === 'function') fn();
  });

  // BOOT
  refreshAppStatus();
  refreshPacksFromNative();
})();
