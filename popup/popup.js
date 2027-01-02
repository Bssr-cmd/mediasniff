/**
 * MediaSniff — Popup Controller
 * Handles UI rendering, downloads, muxing, and user interactions.
 */

const MEDIA_SNIFF_BUILD = 'YT-AUDIO-FIX-2026-09-14-01';
console.log('[MediaSniff Popup] Build:', MEDIA_SNIFF_BUILD);

// ─── State ──────────────────────────────────────────────────────────
let currentTabId = null;
let currentWindowId = null;
let isSidePanelContext = false;
let mediaItems = [];
let activeDownloads = new Map();
let pageTitle = '';
let pageUrl = '';
let pageThumbnail = null;

let currentMinSize = 0;
let currentQualityPref = 'highest';
let currentParallelPref = 2;
let detectedPlaylistId = null;
let detectedPlaylistUrl = null;
let loadedPlaylist = null;
let playlistSelectedIds = new Set();
let playlistBatchState = {
  mode: 'video', // 'video' | 'audio'
  height: 1080,
  audioExt: 'm4a',
  embedMkv: false,
  useYtDlp: false
};

// ─── DOM References ─────────────────────────────────────────────────
const mediaListEl = document.getElementById('mediaList');
const emptyStateEl = document.getElementById('emptyState');
const headerSubtitle = document.getElementById('headerSubtitle');
const settingsBtn = document.getElementById('settingsBtn');
const closeSettingsBtn = document.getElementById('closeSettingsBtn');
const settingsPanel = document.getElementById('settingsPanel');
const companionStatusPill = document.getElementById('companionStatusPill');
const clearBtn = document.getElementById('clearBtn');
const sidePanelBtn = document.getElementById('sidePanelBtn');
const scanBtn = document.getElementById('scanBtn');
const tabMediaBtn = document.getElementById('tabMediaBtn');
const tabPlaylistBtn = document.getElementById('tabPlaylistBtn');
const tabDownloadsBtn = document.getElementById('tabDownloadsBtn');
const playlistDot = document.getElementById('playlistDot');
const downloadsBadge = document.getElementById('downloadsBadge');
const mainMediaView = document.getElementById('mainMediaView');
const emptyTitle = document.getElementById('emptyTitle');
const emptyDesc = document.getElementById('emptyDesc');
const emptyPlaylistBtn = document.getElementById('emptyPlaylistBtn');
const playlistView = document.getElementById('playlistView');
const playlistMetaBar = document.getElementById('playlistMetaBar');
const playlistViewTitle = document.getElementById('playlistViewTitle');
const playlistViewSub = document.getElementById('playlistViewSub');
const playlistUrlInput = document.getElementById('playlistUrlInput');
const loadPlaylistBtn = document.getElementById('loadPlaylistBtn');
const playlistLoading = document.getElementById('playlistLoading');
const playlistError = document.getElementById('playlistError');
const playlistLoadedBody = document.getElementById('playlistLoadedBody');
const playlistFilterInput = document.getElementById('playlistFilterInput');
const playlistSelectAllBtn = document.getElementById('playlistSelectAllBtn');
const playlistSelectNoneBtn = document.getElementById('playlistSelectNoneBtn');
const playlistVideoList = document.getElementById('playlistVideoList');
const playlistSelCount = document.getElementById('playlistSelCount');
const playlistFormatPills = document.getElementById('playlistFormatPills');
const playlistMkvWrap = document.getElementById('playlistMkvWrap');
const playlistMkvCheck = document.getElementById('playlistMkvCheck');
const playlistEngineBtn = document.getElementById('playlistEngineBtn');
const queuePlaylistBtn = document.getElementById('queuePlaylistBtn');
const streamPlaylistBtn = document.getElementById('streamPlaylistBtn');
const downloadsView = document.getElementById('downloadsView');
const downloadsEmpty = document.getElementById('downloadsEmpty');
const dlPlaylistSection = document.getElementById('dlPlaylistSection');
const dlHistorySection = document.getElementById('dlHistorySection');
const clearHistoryBtn = document.getElementById('clearHistoryBtn');
const downloadHistoryList = document.getElementById('downloadHistoryList');
const queuePlaylistTitle = document.getElementById('queuePlaylistTitle');
const queueFolderTag = document.getElementById('queueFolderTag');
const queuePercentTag = document.getElementById('queuePercentTag');
const queueOverallFill = document.getElementById('queueOverallFill');
const queueCountsText = document.getElementById('queueCountsText');
const retryFailedBatchBtn = document.getElementById('retryFailedBatchBtn');
const cancelBatchBtn = document.getElementById('cancelBatchBtn');
const playlistQueueList = document.getElementById('playlistQueueList');
const toastEl = document.getElementById('toast');
let currentPopupView = 'media'; // 'media' | 'playlist' | 'downloads'
let latestBatchSnapshot = null;
let latestHistoryList = [];

// ─── Icons ──────────────────────────────────────────────────────────
const ICONS = {
  video: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="23,7 16,12 23,17"/><rect x="1" y="5" width="15" height="14" rx="2" ry="2"/></svg>`,
  audio: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 18V5l12-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="18" cy="16" r="3"/></svg>`,
  audioSmall: `<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 18V5l12-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="18" cy="16" r="3"/></svg>`,
  subtitle: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="2" y="4" width="20" height="16" rx="2"/><path d="M7 15h4M13 15h4M7 11h10"/></svg>`,
  download: `<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"><path d="M21 15v4a2 2 0 01-2 2H5a2 2 0 01-2-2v-4"/><polyline points="7,10 12,15 17,10"/><line x1="12" y1="15" x2="12" y2="3"/></svg>`,
  copy: `<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 01-2-2V4a2 2 0 012-2h9a2 2 0 012 2v1"/></svg>`,
  mux: `<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M8 3v3a2 2 0 01-2 2H3m18 0h-3a2 2 0 01-2-2V3m0 18v-3a2 2 0 012-2h3M3 16h3a2 2 0 012 2v3"/></svg>`,
  playlist: `<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 12H3"/><path d="M16 6H3"/><path d="M12 18H3"/><path d="m16 12 5 3-5 3v-6Z"/></svg>`,
  rename: `<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 20h9"/><path d="M16.5 3.5a2.121 2.121 0 0 1 3 3L7 19l-4 1 1-4L16.5 3.5z"/></svg>`
};

// ─── Side Panel Context & Active Tab Sync ────────────────────────────
async function detectIsSidePanelContext() {
  try {
    if (typeof location !== 'undefined' && new URLSearchParams(location.search).get('view') === 'sidepanel') {
      return true;
    }
  } catch (_) {}
  try {
    if (typeof window !== 'undefined' && typeof chrome !== 'undefined' && typeof chrome.extension?.getViews === 'function') {
      const popupViews = chrome.extension.getViews({ type: 'popup' });
      if (Array.isArray(popupViews)) {
        return !popupViews.includes(window);
      }
    }
  } catch (_) {}
  try {
    if (typeof window !== 'undefined' && Number(window.innerHeight) > 605) {
      return true;
    }
  } catch (_) {}
  try {
    if (chrome.runtime?.getContexts) {
      const [sidePanels, popups] = await Promise.all([
        chrome.runtime.getContexts({ contextTypes: ['SIDE_PANEL'] }),
        chrome.runtime.getContexts({ contextTypes: ['POPUP'] })
      ]);
      if ((sidePanels?.length || 0) > 0 && (popups?.length || 0) === 0) {
        return true;
      }
    }
  } catch (_) {}
  return false;
}

// ─── Init ───────────────────────────────────────────────────────────
document.addEventListener('DOMContentLoaded', async () => {
  isSidePanelContext = await detectIsSidePanelContext();
  if (isSidePanelContext) {
    document.documentElement?.classList?.add('is-sidepanel');
    document.body?.classList?.add('is-sidepanel');
    if (sidePanelBtn) {
      sidePanelBtn.classList.add('active');
      sidePanelBtn.title = 'Switch back to Popup (turn off Sidebar mode)';
      sidePanelBtn.setAttribute('aria-label', 'Switch back to Popup');
    }
  } else {
    document.documentElement?.classList?.remove('is-sidepanel');
    document.body?.classList?.remove('is-sidepanel');
    if (sidePanelBtn) {
      sidePanelBtn.classList.remove('active');
      sidePanelBtn.title = 'Switch to Sidebar mode';
      sidePanelBtn.setAttribute('aria-label', 'Switch to Sidebar mode');
    }
  }

  let [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
  if (!tab) {
    const tabs = await chrome.tabs.query({ active: true, lastFocusedWindow: true });
    tab = tabs[0];
  }
  if (tab) {
    currentTabId = tab.id;
    currentWindowId = tab.windowId ?? null;
    pageTitle = tab.title || '';
    pageUrl = tab.url || '';
    detectedPlaylistId = extractPlaylistIdFromUrl(pageUrl);
    detectedPlaylistUrl = detectedPlaylistId ? pageUrl : null;
    updatePlaylistBannerState();
  }

function applyThemePref(pref = 'system') {
  const root = document.documentElement;
  if (!root) return;
  if (pref === 'dark' || pref === 'light') {
    root.setAttribute('data-theme', pref);
  } else {
    root.removeAttribute('data-theme');
  }
}

  // Load settings
  const settings = await chrome.storage.local.get({ minSizeFilter: '0', qualityPref: 'highest', themePref: 'system', parallelPref: '2' });
  currentMinSize = parseInt(settings.minSizeFilter, 10);
  currentQualityPref = settings.qualityPref;
  currentParallelPref = Math.max(1, Math.min(4, parseInt(settings.parallelPref, 10) || 2));
  applyThemePref(settings.themePref);
  
  const minSizeSelect = document.getElementById('minSizeFilter');
  const qualitySelect = document.getElementById('qualityPref');
  const themeSelect = document.getElementById('themePref');
  const parallelSelect = document.getElementById('parallelPref');
  if (minSizeSelect) minSizeSelect.value = settings.minSizeFilter;
  if (qualitySelect) qualitySelect.value = settings.qualityPref;
  if (themeSelect) themeSelect.value = settings.themePref || 'system';
  if (parallelSelect) parallelSelect.value = String(currentParallelPref);

  minSizeSelect?.addEventListener('change', (e) => {
    currentMinSize = parseInt(e.target.value, 10);
    chrome.storage.local.set({ minSizeFilter: e.target.value });
    renderMediaList();
  });
  qualitySelect?.addEventListener('change', (e) => {
    currentQualityPref = e.target.value;
    chrome.storage.local.set({ qualityPref: e.target.value });
    renderMediaList();
  });
  parallelSelect?.addEventListener('change', (e) => {
    currentParallelPref = Math.max(1, Math.min(4, parseInt(e.target.value, 10) || 2));
    chrome.storage.local.set({ parallelPref: String(currentParallelPref) });
    chrome.runtime.sendMessage({ type: 'SET_PLAYLIST_CONCURRENCY', concurrency: currentParallelPref }).catch(() => {});
    updatePlaylistFormatUI();
  });
  themeSelect?.addEventListener('change', (e) => {
    const pref = e.target.value || 'system';
    applyThemePref(pref);
    chrome.storage.local.set({ themePref: pref });
  });

  // Listen for real-time updates from background immediately with debounce
  let mediaUpdateTimer = null;
  chrome.runtime.onMessage.addListener((msg) => {
    if (msg.type === 'MEDIA_UPDATED' && (!currentTabId || msg.tabId === currentTabId)) {
      if (mediaUpdateTimer) clearTimeout(mediaUpdateTimer);
      mediaUpdateTimer = setTimeout(() => {
        loadMedia();
      }, 300);
    }

    if (msg.type === 'PLAYLIST_BATCH_PROGRESS' && msg.batch) {
      renderBatchState(msg.batch);
      updateDownloadsBadge();
    }

    if (msg.type === 'DOWNLOAD_STATE_UPDATED' && msg.state) {
      if (msg.state.batch) renderBatchState(msg.state.batch);
      if (Array.isArray(msg.state.history)) renderDownloadHistory(msg.state.history);
      updateDownloadsBadge();
    }

    if (msg.type === 'BACKGROUND_DOWNLOAD_PROGRESS') {
      const { itemId, status, percent, statusLabel, speedLabel } = msg;

      if (status === 'complete' || status === 'failed' || status === 'cancelled') {
        activeDownloads.delete(itemId);
        activeDownloads.delete(String(itemId));
      } else {
        const entry = { itemId, status, percent, statusLabel, speedLabel };
        activeDownloads.set(itemId, entry);
        activeDownloads.set(String(itemId), entry);
      }

      updateSingleDownloadRowInPlace(itemId, status, percent, statusLabel, speedLabel);
      updateDownloadsBadge();

      const progressEl = document.getElementById(`progress-${itemId}`);
      const fillEl = document.getElementById(`progressFill-${itemId}`);
      const statusEl = document.getElementById(`progressStatus-${itemId}`);
      const percentEl = document.getElementById(`progressPercent-${itemId}`);
      const dlBtn = document.getElementById(`dl-${itemId}`);
      const muxBtn = document.getElementById(`mux-${itemId}`);
      const ytdlpBtn = document.getElementById(`ytdlp-${itemId}`);
      const audioBtn = document.getElementById(`audioBtn-${itemId}`);

      if (status === 'complete' || status === 'failed' || status === 'cancelled') {
        if (progressEl) progressEl.classList.remove('active');
        if (dlBtn) dlBtn.disabled = false;
        if (muxBtn) muxBtn.disabled = false;
        if (ytdlpBtn) ytdlpBtn.disabled = false;
        if (audioBtn) audioBtn.disabled = false;
        if (status === 'complete') {
          showToast(statusLabel);
        } else if (status === 'failed') {
          showToast(statusLabel || 'Download failed');
          if (msg.errorType === 'STREAM_TOO_LARGE') {
            const moreBody = document.getElementById(`more-body-${itemId}`);
            const moreBtn = document.getElementById(`more-btn-${itemId}`);
            if (moreBody) moreBody.classList.remove('hidden');
            if (moreBtn) moreBtn.setAttribute('aria-expanded', 'true');
            const s2dBtn = document.getElementById(`streamToDisk-${itemId}`);
            if (s2dBtn) {
              s2dBtn.style.background = 'var(--accent)';
              s2dBtn.style.color = '#fff';
              s2dBtn.style.borderColor = 'var(--accent)';
              s2dBtn.focus();
            }
          }
        } else if (status === 'cancelled') {
          showToast(statusLabel || 'Download cancelled');
        }
      } else {
        if (progressEl) progressEl.classList.add('active');
        if (dlBtn) dlBtn.disabled = true;
        if (muxBtn) muxBtn.disabled = true;
        if (ytdlpBtn) ytdlpBtn.disabled = true;
        if (audioBtn) audioBtn.disabled = true;
        if (fillEl) fillEl.style.width = `${percent}%`;
        if (percentEl) percentEl.textContent = `${percent}%`;
        if (statusEl) statusEl.textContent = (statusLabel || 'Downloading...') + (speedLabel ? ' · ' + speedLabel : '');
      }
    }
  });

  // Safe non-blocking GitHub update check (popup.github.update_notifier)
  try {
    popup?.github?.update_notifier?.init?.();
  } catch (_) {}

  await loadMedia();

  // Actively trigger on-demand scan across all frames
  if (currentTabId) {
    chrome.tabs.sendMessage(currentTabId, { type: 'SCAN_MEDIA_NOW' }, () => {
      if (chrome.runtime.lastError) {
        chrome.scripting.executeScript({
          target: { tabId: currentTabId, allFrames: true },
          files: ['content/content.js']
        }).catch(() => {});
        chrome.scripting.executeScript({
          target: { tabId: currentTabId, allFrames: true },
          files: ['content/inject.js'],
          world: 'MAIN'
        }).then(() => {
          setTimeout(() => {
            chrome.tabs.sendMessage(currentTabId, { type: 'SCAN_MEDIA_NOW' }).catch(() => {});
          }, 100);
        }).catch(() => {});
      }
    });
    setTimeout(loadMedia, 300);
    setTimeout(loadMedia, 800);
    setTimeout(loadMedia, 1500);
  }

  // Fetch page thumbnail
  if (currentTabId) {
    chrome.runtime.sendMessage({ type: 'GET_THUMBNAIL', tabId: currentTabId }, (resp) => {
      if (resp?.thumbnail) pageThumbnail = resp.thumbnail;
    });
  }

  settingsBtn.addEventListener('click', () => {
    const isOpen = settingsPanel.classList.toggle('open');
    settingsBtn.classList.toggle('active', isOpen);
  });

  closeSettingsBtn?.addEventListener('click', () => {
    settingsPanel.classList.remove('open');
    settingsBtn.classList.remove('active');
  });

  // Companion & optional tabs permission toggle handling
  const advancedToggle = document.getElementById('advancedToggle');

  chrome.storage.local.get({ advancedEnabled: true }, async (data) => {
    const hasTabsPerm = await chrome.permissions.contains({ permissions: ['tabs'] }).catch(() => false);
    advancedToggle.checked = Boolean(data.advancedEnabled || hasTabsPerm);
    updateAdvancedUIState();
  });

  advancedToggle.addEventListener('change', async () => {
    if (advancedToggle.checked) {
      const granted = await chrome.permissions.request({ permissions: ['tabs'] }).catch(() => false);
      if (granted) {
        chrome.storage.local.set({ advancedEnabled: true });
      } else {
        advancedToggle.checked = false;
        chrome.storage.local.set({ advancedEnabled: false });
      }
    } else {
      await chrome.permissions.remove({ permissions: ['tabs'] }).catch(() => {});
      chrome.storage.local.set({ advancedEnabled: false });
    }
    updateAdvancedUIState();
  });

  async function updateAdvancedUIState() {
    const permGranted = await chrome.permissions.contains({ permissions: ['tabs'] }).catch(() => false);
    let nativeHostAvailable = false;
    try {
      const resp = await chrome.runtime.sendMessage({ type: 'NATIVE_PING' });
      nativeHostAvailable = resp?.available === true;
    } catch (e) {
      nativeHostAvailable = false;
    }

    if (companionStatusPill) {
      companionStatusPill.classList.remove('connected', 'offline', 'disabled');
      if (nativeHostAvailable) {
        companionStatusPill.textContent = 'Connected';
        companionStatusPill.classList.add('connected');
      } else if (!permGranted && !advancedToggle.checked) {
        companionStatusPill.textContent = 'Disabled';
        companionStatusPill.classList.add('disabled');
      } else {
        companionStatusPill.textContent = 'Offline';
        companionStatusPill.classList.add('offline');
      }
    }
  }

  clearBtn?.addEventListener('click', async () => {
    if (currentPopupView === 'downloads') {
      const resp = await chrome.runtime.sendMessage({ type: 'CLEAR_DOWNLOAD_HISTORY' }).catch(() => null);
      if (resp?.state?.history) renderDownloadHistory(resp.state.history);
      updateDownloadsBadge();
      showToast('Cleared finished download history');
      return;
    }
    if (currentTabId) {
      await chrome.runtime.sendMessage({ type: 'CLEAR_MEDIA', tabId: currentTabId });
      mediaItems = [];
      renderMediaList();
      showToast('Cleared all detected media');
    }
  });

  scanBtn?.addEventListener('click', () => {
    if (currentTabId) {
      scanBtn.classList.add('spinning');
      setTimeout(() => scanBtn.classList.remove('spinning'), 800);
      chrome.tabs.sendMessage(currentTabId, { type: 'SCAN_MEDIA_NOW' }).catch(() => {});
      showToast('Scanning page for media...');
      setTimeout(loadMedia, 500);
    }
  });

  if (sidePanelBtn && !sidePanelBtn.dataset.wired) {
    sidePanelBtn.dataset.wired = '1';
    sidePanelBtn.addEventListener('click', async () => {
      if (isSidePanelContext) {
        try {
          await chrome.storage?.local?.set?.({ uiDisplayMode: 'popup' });
          await chrome.sidePanel?.setPanelBehavior?.({ openPanelOnActionClick: false });
          await chrome.action?.setPopup?.({ popup: 'popup/popup.html' });
          await chrome.runtime.sendMessage({ type: 'SET_UI_DISPLAY_MODE', mode: 'popup' }).catch(() => null);
        } catch (_) {}
        window.close();
        return;
      }
      if (!chrome.sidePanel?.open) {
        showToast('Side Panel is not supported in this browser version');
        return;
      }
      try {
        const openTarget = currentWindowId != null
          ? { windowId: currentWindowId }
          : (currentTabId != null ? { tabId: currentTabId } : null);
        if (!openTarget) {
          showToast('No active browser window found for Side Panel');
          return;
        }
        // Open sidePanel synchronously inside user gesture, then make toolbar icon exclusive to sidebar
        const openPromise = chrome.sidePanel.open(openTarget);
        const modePromise = Promise.all([
          chrome.storage?.local?.set?.({ uiDisplayMode: 'sidepanel' }),
          chrome.action?.setPopup?.({ popup: '' }),
          chrome.sidePanel?.setPanelBehavior?.({ openPanelOnActionClick: true }),
          chrome.runtime.sendMessage({ type: 'SET_UI_DISPLAY_MODE', mode: 'sidepanel' }).catch(() => null)
        ]).catch(() => {});
        await openPromise;
        await modePromise;
        window.close();
      } catch (err) {
        showToast(err?.message || 'Unable to open Side Panel');
      }
    });
  }

  // Keep Side Panel synced automatically as the user switches tabs or navigates
  if (isSidePanelContext && !window.__msSidePanelTabsWired) {
    window.__msSidePanelTabsWired = true;
    const switchActiveTabContext = (nextTab) => {
      if (!nextTab?.id) return;
      currentTabId = nextTab.id;
      currentWindowId = nextTab.windowId ?? currentWindowId;
      pageTitle = nextTab.title || '';
      pageUrl = nextTab.url || '';
      pageThumbnail = null;
      detectedPlaylistId = extractPlaylistIdFromUrl(pageUrl);
      detectedPlaylistUrl = detectedPlaylistId ? pageUrl : null;
      updatePlaylistBannerState();
      loadMedia();
      chrome.runtime.sendMessage({ type: 'GET_THUMBNAIL', tabId: currentTabId }, (resp) => {
        if (resp?.thumbnail) pageThumbnail = resp.thumbnail;
      });
    };

    chrome.tabs?.onActivated?.addListener(async (activeInfo) => {
      if (currentWindowId != null && activeInfo.windowId !== currentWindowId) return;
      try {
        const nextTab = await chrome.tabs.get(activeInfo.tabId);
        if (nextTab) switchActiveTabContext(nextTab);
      } catch (_) {}
    });

    chrome.tabs?.onUpdated?.addListener((tabId, changeInfo, updatedTab) => {
      if (tabId !== currentTabId) return;
      if (changeInfo.url || changeInfo.title || changeInfo.status === 'complete') {
        if (updatedTab?.url) pageUrl = updatedTab.url;
        if (updatedTab?.title) pageTitle = updatedTab.title;
        detectedPlaylistId = extractPlaylistIdFromUrl(pageUrl);
        detectedPlaylistUrl = detectedPlaylistId ? pageUrl : null;
        updatePlaylistBannerState();
        if (changeInfo.url || changeInfo.status === 'complete') {
          loadMedia();
        }
      }
    });
  }

  // Playlist & 3-Tab Navigation wiring
  const syncPlaylistFormatDefaults = () => {
    const prefHeight = parseInt(currentQualityPref, 10);
    if (!isNaN(prefHeight) && [2160, 1080, 720, 480, 360].includes(prefHeight)) {
      playlistBatchState.height = prefHeight;
    } else if (currentQualityPref === 'lowest') {
      playlistBatchState.height = 360;
    } else {
      playlistBatchState.height = 1080;
    }
    playlistBatchState.embedMkv = playlistBatchState.height >= 1440;
    updatePlaylistFormatUI();
  };

  tabMediaBtn?.addEventListener('click', () => setActivePopupView('media'));
  tabPlaylistBtn?.addEventListener('click', () => {
    syncPlaylistFormatDefaults();
    openPlaylistView(detectedPlaylistUrl || pageUrl);
  });
  tabDownloadsBtn?.addEventListener('click', async () => {
    setActivePopupView('downloads');
    const dlState = await chrome.runtime.sendMessage({ type: 'GET_DOWNLOAD_STATE' }).catch(() => null);
    if (dlState) applyFullDownloadState(dlState);
  });

  emptyPlaylistBtn?.addEventListener('click', () => {
    syncPlaylistFormatDefaults();
    openPlaylistView(detectedPlaylistUrl || pageUrl);
  });

  loadPlaylistBtn?.addEventListener('click', () => {
    const targetUrl = playlistUrlInput?.value.trim();
    if (targetUrl) loadPlaylistFromUrl(targetUrl);
  });
  playlistUrlInput?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      const targetUrl = playlistUrlInput.value.trim();
      if (targetUrl) loadPlaylistFromUrl(targetUrl);
    }
  });
  playlistFilterInput?.addEventListener('input', () => renderPlaylistVideos());
  playlistSelectAllBtn?.addEventListener('click', () => {
    for (const v of getFilteredPlaylistVideos()) playlistSelectedIds.add(v.videoId);
    renderPlaylistVideos();
  });
  playlistSelectNoneBtn?.addEventListener('click', () => {
    for (const v of getFilteredPlaylistVideos()) playlistSelectedIds.delete(v.videoId);
    renderPlaylistVideos();
  });

  playlistFormatPills?.addEventListener('click', (e) => {
    const pill = e.target.closest('.pl-pill');
    if (!pill) return;
    if (pill.dataset.mode === 'audio') {
      playlistBatchState.mode = 'audio';
      playlistBatchState.audioExt = pill.dataset.ext || 'm4a';
      if (playlistBatchState.audioExt === 'mp3') {
        playlistBatchState.useYtDlp = true;
      }
    } else {
      playlistBatchState.mode = 'video';
      playlistBatchState.height = parseInt(pill.dataset.height, 10) || 1080;
      if (playlistBatchState.height >= 1440) {
        playlistBatchState.embedMkv = true;
      }
    }
    updatePlaylistFormatUI();
  });

  playlistMkvCheck?.addEventListener('change', () => {
    playlistBatchState.embedMkv = Boolean(playlistMkvCheck.checked);
    updatePlaylistFormatUI();
  });

  playlistEngineBtn?.addEventListener('click', () => {
    playlistBatchState.useYtDlp = !playlistBatchState.useYtDlp;
    updatePlaylistFormatUI();
  });

  queuePlaylistBtn?.addEventListener('click', handleQueuePlaylistBatch);
  streamPlaylistBtn?.addEventListener('click', handleStreamPlaylistToDisk);

  clearHistoryBtn?.addEventListener('click', async () => {
    const resp = await chrome.runtime.sendMessage({ type: 'CLEAR_DOWNLOAD_HISTORY' }).catch(() => null);
    if (resp?.state) applyFullDownloadState(resp.state);
    showToast('Cleared finished download history');
  });

  retryFailedBatchBtn?.addEventListener('click', async () => {
    const resp = await chrome.runtime.sendMessage({ type: 'RETRY_FAILED_PLAYLIST_ITEMS' }).catch(() => null);
    if (resp?.batch) {
      renderBatchState(resp.batch);
      updateDownloadsBadge();
    }
    showToast(resp?.retried ? `Retrying ${resp.retried} item${resp.retried === 1 ? '' : 's'}...` : 'No failed items to retry');
  });

  cancelBatchBtn?.addEventListener('click', async () => {
    const resp = await chrome.runtime.sendMessage({ type: 'CANCEL_PLAYLIST_BATCH' }).catch(() => null);
    if (resp?.batch) {
      renderBatchState(resp.batch);
      updateDownloadsBadge();
    }
    showToast(latestBatchSnapshot?.active ? 'Playlist batch cancelled' : 'Cleared playlist queue');
  });

  // Restore full persisted download queue & history on popup open
  const dlState = await chrome.runtime.sendMessage({ type: 'GET_DOWNLOAD_STATE' }).catch(() => null);
  if (dlState) {
    applyFullDownloadState(dlState);
    const hasActiveWork = Boolean(dlState.batch?.active || (dlState.active && dlState.active.length > 0));
    if (hasActiveWork) {
      setActivePopupView('downloads');
    }
  }
});

// ─── Load Media from Background ─────────────────────────────────────
async function loadMedia() {
  if (!currentTabId) return;
  try {
    const [mediaResp, activeDlResp] = await Promise.all([
      chrome.runtime.sendMessage({ type: 'GET_MEDIA', tabId: currentTabId }).catch(() => null),
      chrome.runtime.sendMessage({ type: 'GET_ACTIVE_DOWNLOADS' }).catch(() => null)
    ]);
    if (activeDlResp?.downloads) {
      for (const dl of activeDlResp.downloads) {
        activeDownloads.set(dl.itemId, dl);
        activeDownloads.set(String(dl.itemId), dl);
      }
    }
    mediaItems = mediaResp?.media || [];
    detectedPlaylistId = mediaResp?.playlistId || extractPlaylistIdFromUrl(pageUrl);
    detectedPlaylistUrl = mediaResp?.playlistUrl || (detectedPlaylistId ? pageUrl : null);
    updatePlaylistBannerState();
    renderMediaList();
  } catch (e) {
    console.warn('[MediaSniff] Failed to load media from background:', e);
  }
}

function restoreDownloadUI(dl) {
  const itemId = dl.itemId;
  const progressEl = document.getElementById(`progress-${itemId}`);
  const fillEl = document.getElementById(`progressFill-${itemId}`);
  const statusEl = document.getElementById(`progressStatus-${itemId}`);
  const percentEl = document.getElementById(`progressPercent-${itemId}`);
  const dlBtn = document.getElementById(`dl-${itemId}`);
  const muxBtn = document.getElementById(`mux-${itemId}`);
  const ytdlpBtn = document.getElementById(`ytdlp-${itemId}`);
  const audioBtn = document.getElementById(`audioBtn-${itemId}`);

  if (progressEl) {
    progressEl.classList.add('active');
    if (dlBtn) dlBtn.disabled = true;
    if (muxBtn) muxBtn.disabled = true;
    if (ytdlpBtn) ytdlpBtn.disabled = true;
    if (audioBtn) audioBtn.disabled = true;
    if (fillEl) fillEl.style.width = `${dl.percent}%`;
    if (percentEl) percentEl.textContent = `${dl.percent}%`;
    if (statusEl) statusEl.textContent = (dl.statusLabel || 'Downloading...') + (dl.speedLabel ? ' · ' + dl.speedLabel : '');
  }
}

// ─── Render ─────────────────────────────────────────────────────────
function renderMediaList() {
  // Apply minSizeFilter
  const filteredItems = mediaItems.filter(item => {
    if (currentMinSize > 0 && item.size && item.size < currentMinSize) return false;
    return true;
  });

  const count = filteredItems.length;
  headerSubtitle.textContent = count > 0
    ? `${count} media item${count !== 1 ? 's' : ''} detected`
    : 'Scanning for media...';

  if (count === 0 && activeDownloads.size === 0) {
    mediaListEl.innerHTML = '';
    emptyStateEl.classList.add('visible');
    if (detectedPlaylistId && emptyTitle && emptyDesc && emptyPlaylistBtn) {
      emptyTitle.textContent = 'YouTube Playlist Ready';
      emptyDesc.innerHTML = 'Select and batch download videos or audio tracks<br>from this playlist directly.';
      emptyPlaylistBtn.classList.remove('hidden');
    } else if (emptyTitle && emptyDesc && emptyPlaylistBtn) {
      emptyTitle.textContent = 'No media detected';
      emptyDesc.innerHTML = 'Browse a page with video or audio content.<br>MediaSniff will automatically detect it.';
      emptyPlaylistBtn.classList.add('hidden');
    }
    return;
  }

  emptyStateEl.classList.remove('visible');

  // Sort: streams first, then by size/timestamp
  const sorted = [...filteredItems].sort((a, b) => {
    const typeOrder = { stream: 0, video: 1, audio: 2, subtitle: 3 };
    const ta = typeOrder[a.type] ?? 9;
    const tb = typeOrder[b.type] ?? 9;
    if (ta !== tb) return ta - tb;
    return b.timestamp - a.timestamp;
  });

  const currentItemCardIds = new Set();

  for (const item of sorted) {
    const cardId = `card-${item.id}`;
    currentItemCardIds.add(cardId);
    let card = document.getElementById(cardId);

    if (card) {
      const prevParsed = card.dataset.parsed;
      const prevVariants = card.dataset.variants;
      const nextMetaSig = `${item.audioRenditions?.length || 0}:${item.subtitles?.length || 0}:${item.availableQualities?.length || 0}`;
      if (prevParsed !== String(item.parsed) || prevVariants !== String(item.variants?.length || 0) || card.dataset.metaSig !== nextMetaSig) {
        const newCard = createMediaCard(item);
        card.replaceWith(newCard);
        card = newCard;
      } else {
        if (card.parentElement !== mediaListEl) {
          mediaListEl.appendChild(card);
        }
        updateMediaCard(card, item);
      }
    } else {
      card = createMediaCard(item);
      mediaListEl.appendChild(card);
    }

    // Ensure active download state is applied to this card
    const activeDl = activeDownloads.get(item.id) || activeDownloads.get(String(item.id));
    if (activeDl) {
      restoreDownloadUI(activeDl);
    }
  }

  // Remove cards that no longer exist (unless they have an active download)
  for (const child of Array.from(mediaListEl.children)) {
    if (child.id && child.id.startsWith('card-') && !currentItemCardIds.has(child.id)) {
      const rawId = child.id.replace('card-', '');
      const hasActive = activeDownloads.has(rawId) || activeDownloads.has(parseInt(rawId));
      if (!hasActive) {
        child.remove();
      }
    }
  }
}

function updateMediaCard(card, item) {
  // Update duration badge if available
  const badgesContainer = card.querySelector('.card-badges');
  if (item.totalDuration > 0 && badgesContainer) {
    const durText = formatDuration(item.totalDuration);
    let durBadge = card.querySelector('.badge.duration');
    if (durBadge) {
      if (durBadge.textContent !== durText) durBadge.textContent = durText;
    } else if (durText) {
      const span = document.createElement('span');
      span.className = 'badge duration';
      span.textContent = durText;
      badgesContainer.appendChild(span);
    }
  }
  // Update segment count badge if changed
  let segBadge = card.querySelector('.badge.segments');
  if (item.segmentCount > 0) {
    const text = `${item.segmentCount} segs`;
    if (segBadge) {
      if (segBadge.textContent !== text) {
        segBadge.textContent = text;
      }
    } else if (badgesContainer) {
      const span = document.createElement('span');
      span.className = 'badge segments';
      span.textContent = text;
      badgesContainer.appendChild(span);
    }
  }
  // Update displayed filename if metadata/title improved and user hasn't manually renamed
  if (!item.customFilename) {
    const filenameEl = card.querySelector(`#filename-text-${item.id}`);
    if (filenameEl && document.activeElement?.tagName !== 'INPUT') {
      const updatedName = getSmartName(item);
      if (updatedName && filenameEl.textContent !== updatedName) {
        filenameEl.textContent = updatedName;
        filenameEl.title = updatedName;
      }
    }
  }
  // Update size badge if available
  if (item.sizeLabel && item.sizeLabel !== 'Unknown' && item.sizeLabel.toUpperCase() !== item.streamType?.toUpperCase() && badgesContainer) {
    let sizeBadge = card.querySelector('.badge.size');
    if (sizeBadge) {
      if (sizeBadge.textContent !== item.sizeLabel) sizeBadge.textContent = item.sizeLabel;
    } else {
      const span = document.createElement('span');
      span.className = 'badge size';
      span.textContent = item.sizeLabel;
      badgesContainer.appendChild(span);
    }
  }
}

// ─── Create Card ────────────────────────────────────────────────────
function createMediaCard(item) {
  const card = document.createElement('div');
  card.className = 'media-card';
  card.id = `card-${item.id}`;
  card.dataset.parsed = String(item.parsed);
  card.dataset.variants = String(item.variants?.length || 0);
  card.dataset.metaSig = `${item.audioRenditions?.length || 0}:${item.subtitles?.length || 0}:${item.availableQualities?.length || 0}`;

  const smartName = getSmartName(item);
  const iconClass = item.type === 'audio' ? 'audio' : item.type === 'subtitle' ? 'subtitle' : '';
  const iconSvg = ICONS[item.type] || ICONS.video;

  const eligibility = getItemEligibility(item);
  const isDrm = eligibility.state === 'DRM_PROTECTED';
  const isUnknown = eligibility.state === 'UNKNOWN';

  const thumbUrl = item.thumbnail || (item.source === 'youtube' && item.youtubeId ? `https://i.ytimg.com/vi/${item.youtubeId}/hqdefault.jpg` : pageThumbnail);

  let html = `
    <div class="card-header">
      ${thumbUrl ? `
        <div class="card-thumb">
          <img src="${escHtml(thumbUrl)}" alt="" loading="lazy" onerror="if(this.src.includes('maxresdefault')){this.src=this.src.replace('maxresdefault','hqdefault')}else{const p=this.closest('.card-thumb');if(p)p.style.display='none';this.style.display='none'}">
        </div>
      ` : ''}
      <div class="media-icon ${iconClass}">${iconSvg}</div>
      <div class="card-info">
        <div class="card-filename-row" id="filename-row-${item.id}">
          <div class="card-filename" id="filename-text-${item.id}" title="${escHtml(smartName)}">${escHtml(smartName)}</div>
          <button class="rename-btn" id="rename-btn-${item.id}" title="Rename">${ICONS.rename}</button>
        </div>
        <div class="card-url" title="${escHtml(item.url)}">${escHtml(truncateUrl(item.url))}</div>
      </div>
    </div>
    <div class="card-badges">
      ${item.source === 'youtube' ? '<span class="badge youtube">YOUTUBE</span>' : item.source === 'instagram' ? '<span class="badge instagram">INSTAGRAM</span>' : `<span class="badge ${item.streamType}">${item.streamType.toUpperCase()}</span>`}
      <span class="badge ${item.type}">${item.type.toUpperCase()}</span>
      ${item.sizeLabel && item.sizeLabel !== 'Unknown' && item.sizeLabel.toUpperCase() !== item.streamType?.toUpperCase() && item.sizeLabel.toUpperCase() !== item.type?.toUpperCase() && item.sizeLabel.toUpperCase() !== item.source?.toUpperCase() ? `<span class="badge size">${item.sizeLabel}</span>` : ''}
      ${item.totalDuration ? `<span class="badge duration">${formatDuration(item.totalDuration)}</span>` : ''}
      ${item.segmentCount > 0 ? `<span class="badge segments">${item.segmentCount} segs</span>` : ''}
      ${isDrm ? `<span class="badge drm" title="${escHtml(eligibility.warning || 'DRM-protected stream')}">⚠️ DRM</span>` : ''}
      ${isUnknown ? `<span class="badge unknown" title="${escHtml(eligibility.warning || 'Unknown protection status')}">⚠️ UNKNOWN</span>` : ''}
      ${item.subtitleTracks?.length > 0 ? `<span class="badge subtitle">CC</span>` : ''}
      ${item.isLive ? `<span class="badge live">● LIVE</span>` : ''}
    </div>`;

  // Quality selector for variants (HLS/DASH/Instagram)
  if (item.variants && item.variants.length >= 1) {
    html += `
    <div class="quality-section">
      <div class="quality-label">Video Quality</div>
      <select class="quality-select" id="quality-${item.id}">
        ${item.variants.map((v, i) => {
          const resStr = (v.resolution && v.resolution !== '0x0') ? ` (${v.resolution})` : '';
          const tag = v.isDash ? ' [HD Mux]' : v.isDirect ? ' [Direct]' : '';
          return `<option value="${i}">${v.label || 'Video'}${resStr}${tag}</option>`;
        }).join('')}
      </select>
    </div>`;
  }

  // YouTube quality selector (uses Cobalt API)
  if (item.source === 'youtube' && item.availableQualities?.length > 0) {
    const uniqueQualities = [...new Map(item.availableQualities.map(q => [q.height, q])).values()];
    html += `
    <div class="quality-section">
      <div class="quality-label">Video Quality</div>
      <select class="quality-select" id="ytquality-${item.id}">
        ${uniqueQualities.map(q => `<option value="${q.height}">${q.label}${q.width > 0 ? ` (${q.width}x${q.height})` : ''}</option>`).join('')}
      </select>
    </div>`;
  }

  // Secondary sections collected into collapsible "Tracks & Advanced" drawer
  let advancedHtml = '';
  const moreSummaryParts = [];

  // Audio rendition selector (compact side-by-side multi-select chips -> drawer when multi or advanced)
  if (item.audioRenditions && item.audioRenditions.length > 0) {
    moreSummaryParts.push(`${item.audioRenditions.length} audio`);
    const defaultAudioIdx = Math.max(0, item.audioRenditions.findIndex(a => a.isDefault));
    advancedHtml += `
    <div class="audio-section quality-section">
      <div class="section-header-row">
        <div class="quality-label">Audio Tracks (${item.audioRenditions.length})</div>
        ${item.audioRenditions.length > 1 ? `
          <div class="bulk-toggle-group">
            <button type="button" class="btn-mini-toggle" id="audioAll-${item.id}" title="Select all audio tracks">All</button>
            <button type="button" class="btn-mini-toggle" id="audioNone-${item.id}" title="Uncheck all audio tracks">None</button>
          </div>
        ` : ''}
      </div>
      <div class="chip-grid" id="audioGrid-${item.id}">
        ${item.audioRenditions.map((a, i) => {
          const shortName = a.name || a.language || `Track ${i + 1}`;
          const fullTitle = `${shortName}${a.label ? ' (' + a.label + ')' : ''}${a.isDefault ? ' [Default]' : ''}`;
          return `
            <label class="chip-option" title="${escAttr(fullTitle)}">
              <input type="checkbox" class="audio-check-${item.id}" id="audio-${item.id}-${i}" value="${i}" ${i === defaultAudioIdx ? 'checked' : ''}>
              <span class="chip-option-text">${escHtml(shortName)}</span>
            </label>
          `;
        }).join('')}
      </div>
    </div>`;
  } else if (item.source === 'youtube' && ((item.directAudioUrls && Object.keys(item.directAudioUrls).length > 0) || item.audioUrl)) {
    const audioOpts = [];
    if (item.directAudioUrls?.['mp4'] || item.directAudioUrls?.['default'] || item.audioUrl) {
      audioOpts.push('<option value="mp4">Original Audio (AAC 128k)</option>');
    }
    if (item.directAudioUrls?.['webm']) {
      audioOpts.push('<option value="webm">High Quality Audio (Opus 160k)</option>');
    }
    if (audioOpts.length > 0) {
      html += `
      <div class="audio-section quality-section">
        <div class="quality-label">Audio Track</div>
        <select class="quality-select" id="audio-${item.id}">
          ${audioOpts.join('')}
        </select>
      </div>`;
    }
  }

  // Subtitle download options — placed inside collapsible drawer
  if (item.subtitles && item.subtitles.length > 0) {
    moreSummaryParts.push(`${item.subtitles.length} subs`);
    advancedHtml += `
    <div class="subtitle-section">
      <div class="section-header-row">
        <div class="quality-label">Captions (${item.subtitles.length})</div>
        <div class="bulk-toggle-group">
          <button type="button" class="btn-mini-toggle" id="subAll-${item.id}" title="Check all captions">All</button>
          <button type="button" class="btn-mini-toggle" id="subNone-${item.id}" title="Uncheck all captions">None</button>
        </div>
      </div>
      <div class="chip-grid" id="subGrid-${item.id}">
        ${item.subtitles.map((sub, i) => {
          const label = sub.language || sub.filename || `Sub ${i + 1}`;
          const fullSubTitle = `${sub.filename || label} (${sub.language || 'und'} · .${sub.format || 'vtt'})`;
          return `
            <label class="chip-option" title="${escAttr(fullSubTitle)}">
              <input type="checkbox" class="sub-check-${item.id}" id="sub-${item.id}-${i}">
              <span class="chip-option-text">${escHtml(label)}</span>
            </label>
          `;
        }).join('')}
      </div>
      <label class="subtitle-checkbox-label" style="margin-top:5px;font-weight:600;color:var(--accent);">
        <input type="checkbox" id="embedMkv-${item.id}">
        Embed checked captions into single .mkv
      </label>
    </div>`;
  }

  // Mux section — shown inside drawer when both video variants and audio renditions exist
  if (item.variants && item.variants.length > 0 && item.audioRenditions && item.audioRenditions.length > 0) {
    const defRend = item.audioRenditions.find(a => a.isDefault) || item.audioRenditions[0];
    advancedHtml += `
    <div class="mux-section">
      <div class="mux-title">${ICONS.mux} Multiplexer</div>
      <div class="mux-description">Combine video + audio tracks into a single file in-browser.</div>
      <div class="mux-tracks">
        <div class="mux-track"><div class="mux-track-dot video"></div>Video: <strong>${escHtml(item.variants[0].label)}</strong></div>
        <div class="mux-track"><div class="mux-track-dot audio"></div>Audio: <strong id="mux-audio-label-${item.id}">${escHtml(defRend?.name || defRend?.language || 'Default')}</strong></div>
      </div>
    </div>`;
  }

  const hasMuxBtn = Boolean((item.variants?.length > 0 && item.audioRenditions?.length > 0) || item.source === 'youtube');
  if (hasMuxBtn) moreSummaryParts.push('Mux');
  moreSummaryParts.push('Stream', 'yt-dlp');

  advancedHtml += `
    <div class="card-secondary-actions">
      ${hasMuxBtn ? `
        <button class="btn btn-mux" id="mux-${item.id}" title="Download & combine video+audio">
          ${ICONS.mux} Mux
        </button>
      ` : ''}
      <button class="btn btn-secondary" id="streamToDisk-${item.id}" title="Stream to disk using File System API (Saves Memory)">
        Stream to Disk
      </button>
      <button class="btn btn-secondary" id="ytdlp-${item.id}" title="Download via yt-dlp native app">
        <span style="font-family:var(--font-mono);font-size:10px;font-weight:600;">yt-dlp</span>
      </button>
      <button class="btn btn-secondary" id="copy-${item.id}" title="Copy URL">
        ${ICONS.copy} Copy URL
      </button>
    </div>`;

  // Primary Action buttons + Progressive Disclosure Drawer
  html += `
    <div class="card-actions">
      <button class="btn btn-download" id="dl-${item.id}" title="Download">
        ${ICONS.download} Download
      </button>
      ${item.type !== 'subtitle' && item.type !== 'audio' ? `
        <button class="btn btn-secondary" id="audioBtn-${item.id}" title="Download audio only">
          ${ICONS.audioSmall} Audio
        </button>
      ` : ''}
      ${(item.source === 'youtube' && extractPlaylistIdFromUrl(item.pageUrl || pageUrl)) ? `
        <button class="btn btn-secondary" id="cardPlaylist-${item.id}" title="Batch download videos from this YouTube playlist">
          ${ICONS.playlist} Playlist
        </button>
      ` : ''}
    </div>
    <div class="card-more-wrap">
      <button type="button" class="card-more-toggle" id="more-btn-${item.id}" aria-expanded="false">
        <span>Tracks &amp; Advanced ▾</span>
        <span class="card-more-meta">${escHtml(moreSummaryParts.join(' · '))}</span>
      </button>
      <div class="card-more-body hidden" id="more-body-${item.id}">
        ${advancedHtml}
      </div>
    </div>
    <div class="progress-container" id="progress-${item.id}">
      <div class="progress-bar-track"><div class="progress-bar-fill" id="progressFill-${item.id}"></div></div>
      <div class="progress-label">
        <span class="progress-status" id="progressStatus-${item.id}">Preparing...</span>
        <div style="display:flex;align-items:center;gap:6px;">
          <span id="progressPercent-${item.id}">0%</span>
          <button class="btn-cancel" id="cancel-${item.id}" title="Cancel Download">✕</button>
        </div>
      </div>
    </div>`;

  card.innerHTML = html;

  const moreBtn = card.querySelector(`#more-btn-${item.id}`);
  const moreBody = card.querySelector(`#more-body-${item.id}`);
  if (moreBtn && moreBody) {
    moreBtn.addEventListener('click', () => {
      const opening = moreBody.classList.contains('hidden');
      moreBody.classList.toggle('hidden', !opening);
      moreBtn.setAttribute('aria-expanded', opening ? 'true' : 'false');
    });
  }

  // Apply qualityPref
  const qualitySelect = card.querySelector(`#quality-${item.id}`) || card.querySelector(`#ytquality-${item.id}`);
  if (qualitySelect && currentQualityPref) {
    let targetOption = null;
    const opts = Array.from(qualitySelect.options);
    if (currentQualityPref === 'highest') {
      targetOption = opts[0];
    } else if (currentQualityPref === 'lowest') {
      targetOption = opts[opts.length - 1];
    } else {
      const targetHeight = parseInt(currentQualityPref);
      for (const opt of opts) {
        if (opt.textContent.includes(`${targetHeight}p`) || opt.text.includes(targetHeight)) {
          targetOption = opt;
          break;
        }
      }
      if (!targetOption) targetOption = opts[0];
    }
    if (targetOption) targetOption.selected = true;
  }

  // ─── Event Listeners ────────────────────────
  // Download button
  const dlBtn = card.querySelector(`#dl-${item.id}`);
  if (dlBtn) {
    if (isDrm) {
      dlBtn.disabled = true;
      dlBtn.title = 'Protected by DRM';
    } else {
      dlBtn.addEventListener('click', () => handleDownload(item));
    }
  }

  // Rename Inline
  const renameBtn = card.querySelector(`#rename-btn-${item.id}`);
  const filenameText = card.querySelector(`#filename-text-${item.id}`);
  if (renameBtn && filenameText) {
    renameBtn.addEventListener('click', () => {
      const currentName = filenameText.textContent;
      const input = document.createElement('input');
      input.type = 'text';
      input.value = currentName;
      input.className = 'rename-input';
      
      const saveName = () => {
        const newName = input.value.trim() || currentName;
        item.customFilename = newName;
        item.filename = newName;
        filenameText.textContent = newName;
        filenameText.title = newName;
        input.replaceWith(filenameText);
      };
      
      input.addEventListener('blur', saveName);
      input.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') {
          e.preventDefault();
          input.blur();
        }
      });
      
      filenameText.replaceWith(input);
      input.focus();
      input.select();
    });
  }

  // Compact bulk toggles & live audio selection summary
  const updateAudioSummary = () => {
    const lbl = card.querySelector(`#mux-audio-label-${item.id}`);
    if (!lbl || !item.audioRenditions?.length) return;
    const checked = Array.from(card.querySelectorAll(`.audio-check-${item.id}:checked`))
      .map(el => item.audioRenditions[parseInt(el.value, 10)])
      .filter(Boolean);
    if (checked.length === 0) {
      const def = item.audioRenditions.find(a => a.isDefault) || item.audioRenditions[0];
      lbl.textContent = `${def?.name || def?.language || 'Default'} (default fallback)`;
    } else if (checked.length === 1) {
      lbl.textContent = checked[0].name || checked[0].language || 'Audio 1';
    } else if (checked.length <= 3) {
      lbl.textContent = `${checked.map(c => c.name || c.language).join(' + ')} (.mkv)`;
    } else {
      lbl.textContent = `${checked.length} audio tracks (.mkv)`;
    }
  };
  card.querySelectorAll(`.audio-check-${item.id}`).forEach(cb => {
    cb.addEventListener('change', updateAudioSummary);
  });
  const audioAllBtn = card.querySelector(`#audioAll-${item.id}`);
  const audioNoneBtn = card.querySelector(`#audioNone-${item.id}`);
  if (audioAllBtn) {
    audioAllBtn.addEventListener('click', () => {
      card.querySelectorAll(`.audio-check-${item.id}`).forEach(cb => { cb.checked = true; });
      updateAudioSummary();
    });
  }
  if (audioNoneBtn) {
    audioNoneBtn.addEventListener('click', () => {
      card.querySelectorAll(`.audio-check-${item.id}`).forEach(cb => { cb.checked = false; });
      updateAudioSummary();
    });
  }
  const subAllBtn = card.querySelector(`#subAll-${item.id}`);
  const subNoneBtn = card.querySelector(`#subNone-${item.id}`);
  if (subAllBtn) {
    subAllBtn.addEventListener('click', () => {
      card.querySelectorAll(`.sub-check-${item.id}`).forEach(cb => { cb.checked = true; });
    });
  }
  if (subNoneBtn) {
    subNoneBtn.addEventListener('click', () => {
      card.querySelectorAll(`.sub-check-${item.id}`).forEach(cb => { cb.checked = false; });
    });
  }

  // Mux button
  const muxBtn = card.querySelector(`#mux-${item.id}`);
  if (muxBtn) {
    if (item.source === 'youtube' || (item.url && (item.url.includes('youtube.com') || item.url.includes('googlevideo.com')))) {
      muxBtn.addEventListener('click', () => handleYouTubeMux(item));
    } else {
      muxBtn.addEventListener('click', () => handleMuxDownload(item));
    }
  }

  // Audio-only button
  const audioBtn = card.querySelector(`#audioBtn-${item.id}`);
  if (audioBtn) {
    if (isDrm) {
      audioBtn.disabled = true;
      audioBtn.title = 'Protected by DRM';
    } else {
      audioBtn.addEventListener('click', () => handleAudioOnlyDownload(item));
    }
  }

  const streamToDiskBtn = card.querySelector(`#streamToDisk-${item.id}`);
  if (streamToDiskBtn) {
    streamToDiskBtn.addEventListener('click', () => {
      const eligibility = getItemEligibility(item);
      if (eligibility.showWarning) {
        showToast(`⚠️ ${eligibility.warning}`);
      }
      const { ytQuality, qualityIndex } = getSelectedQualityOptions(item);
      const { embedMkv, subIndices, audioIndices, audioIndex } = getMkvMuxOptions(item);
      const isYt = item.source === 'youtube' || (item.url && (item.url.includes('youtube.com') || item.url.includes('googlevideo.com')));
      let filename = getSmartName(item);
      if (embedMkv || audioIndices.length > 1) {
        filename = filename.replace(/\.[^.]+$/, '') + '.mkv';
      }
      const params = new URLSearchParams({
        itemId: item.id,
        tabId: String(currentTabId || ''),
        filename,
        qualityIndex: String(qualityIndex),
        audioIndex: String(audioIndex),
        ytQuality: ytQuality || '1080',
        isYouTube: isYt ? '1' : '0',
        embedMkv: embedMkv ? '1' : '0',
        subIndices: subIndices.join(','),
        audioIndices: audioIndices.join(',')
      });
      const url = chrome.runtime.getURL(`downloader.html?${params.toString()}`);
      chrome.tabs.create({ url });
    });
  }

  // Copy URL
  card.querySelector(`#copy-${item.id}`).addEventListener('click', () => {
    const url = getSelectedUrl(item);
    navigator.clipboard.writeText(url);
    showToast('URL copied to clipboard');
  });

  // Card Playlist button (when watching a video inside a playlist)
  const cardPlaylistBtn = card.querySelector(`#cardPlaylist-${item.id}`);
  if (cardPlaylistBtn) {
    cardPlaylistBtn.addEventListener('click', () => {
      openPlaylistView(item.pageUrl || detectedPlaylistUrl || pageUrl);
    });
  }

  // Native yt-dlp download
  card.querySelector(`#ytdlp-${item.id}`).addEventListener('click', () => {
    const { ytQuality, qualityIndex } = getSelectedQualityOptions(item);
    const { embedMkv, subIndices, subLangs, audioIndices, audioLangs, audioTrackId, allAudio, wantsEmbedSubs } = getMkvMuxOptions(item);
    let filename = getSmartName(item);
    if (embedMkv || audioIndices.length > 1 || subIndices.length > 0) {
      filename = filename.replace(/\.[^.]+$/, '') + '.mkv';
    }
    setCardDownloadStarting(item.id, `Connecting to yt-dlp${ytQuality ? ` (${ytQuality}p)` : ''}...`);
    chrome.runtime.sendMessage({
      type: 'START_DOWNLOAD',
      itemId: item.id,
      item,
      downloadType: 'ytdlp',
      options: {
        filename,
        ytQuality: ytQuality || undefined,
        quality: ytQuality || undefined,
        qualityIndex,
        embedMkv: wantsEmbedSubs,
        subIndices,
        subLangs,
        audioIndices,
        audioLangs,
        audioTrackId,
        allAudio
      }
    });
  });

  // Cancel button
  card.querySelector(`#cancel-${item.id}`).addEventListener('click', () => {
    activeDownloads.delete(item.id);
    activeDownloads.delete(String(item.id));
    chrome.runtime.sendMessage({ type: 'CANCEL_DOWNLOAD', itemId: item.id });
    const progressEl = card.querySelector(`#progress-${item.id}`);
    const dlBtn = card.querySelector(`#dl-${item.id}`);
    const muxBtn = card.querySelector(`#mux-${item.id}`);
    const ytdlpBtn = card.querySelector(`#ytdlp-${item.id}`);
    const audioBtn = card.querySelector(`#audioBtn-${item.id}`);
    if (progressEl) progressEl.classList.remove('active');
    if (dlBtn) dlBtn.disabled = false;
    if (muxBtn) muxBtn.disabled = false;
    if (ytdlpBtn) ytdlpBtn.disabled = false;
    if (audioBtn) audioBtn.disabled = false;
    showToast('Download cancelled');
  });

  // If this item is actively downloading, restore its UI state immediately
  const initialActiveDl = activeDownloads.get(item.id) || activeDownloads.get(String(item.id));
  if (initialActiveDl) {
    const progressEl = card.querySelector(`#progress-${item.id}`);
    const fillEl = card.querySelector(`#progressFill-${item.id}`);
    const statusEl = card.querySelector(`#progressStatus-${item.id}`);
    const percentEl = card.querySelector(`#progressPercent-${item.id}`);
    const dlBtn = card.querySelector(`#dl-${item.id}`);
    const muxBtn = card.querySelector(`#mux-${item.id}`);
    const ytdlpBtn = card.querySelector(`#ytdlp-${item.id}`);
    const audioBtn = card.querySelector(`#audioBtn-${item.id}`);

    if (progressEl) progressEl.classList.add('active');
    if (dlBtn) dlBtn.disabled = true;
    if (muxBtn) muxBtn.disabled = true;
    if (ytdlpBtn) ytdlpBtn.disabled = true;
    if (audioBtn) audioBtn.disabled = true;
    if (fillEl) fillEl.style.width = `${initialActiveDl.percent}%`;
    if (percentEl) percentEl.textContent = `${initialActiveDl.percent}%`;
    if (statusEl) statusEl.textContent = (initialActiveDl.statusLabel || 'Downloading...') + (initialActiveDl.speedLabel ? ' · ' + initialActiveDl.speedLabel : '');
  }

  return card;
}

// ─── Smart Context Naming (VDH Priority & Unicode-safe) ─────────────
function getSmartName(item) {
  let name = '';

  const isGeneric = (str) => {
    if (!str || typeof str !== 'string') return true;
    const stem = str.trim().replace(/\.(mp4|webm|mkv|ts|m4s|m4a|mp3|vtt|srt|m3u8|mpd|aac|flv|mov)$/i, '').trim();
    const s = stem.toLowerCase();
    if (!s) return true;
    if (
      s === 'live video stream' || s === 'hls video' || s === 'hls stream' ||
      s === 'dash video' || s === 'dash stream' || s === 'media' ||
      s === 'download' || s === 'video' || s === 'audio' || s === 'untitled' ||
      s === 'instagram' || s === 'instagram reel' || s === 'youtube' ||
      s === 'vimeo' || s === 'facebook' || s === 'tiktok' || s === 'watch' ||
      /^\(\d+\)\s*(?:instagram|youtube|facebook|x|twitter)$/i.test(s) ||
      s === 'create next app' || s === 'next.js app' || s === 'react app' ||
      s === 'vite app' || s === 'vite + react' || s === 'vue app' || s === 'document' ||
      /^(?:master|index|playlist|chunklist|manifest|stream|prog|output|file|clip|segment|seg|video|audio|media|v?\d+p|\d+k|\d+x\d+)$/i.test(s)
    ) {
      return true;
    }
    // Opaque hex/UUID/hash identifiers with no whitespace (e.g. CDN file hashes)
    if (/^[0-9a-f]{12,}$/i.test(s)) return true;
    if (/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(s)) return true;
    if (!/\s/.test(stem) && stem.length >= 18 && /[0-9]/.test(stem) && /[a-zA-Z]/.test(stem) && /^[A-Za-z0-9_-]+$/.test(stem)) {
      return true;
    }
    return false;
  };

  const cleanTitleString = (raw) => {
    if (!raw || typeof raw !== 'string') return '';
    return raw
      .normalize('NFC')
      .replace(/\s*[-–—|]\s*(YouTube|Vimeo|Dailymotion|Twitch|Facebook|Twitter|X).*$/i, '')
      .replace(/\s*[-–—|]\s*Watch.*$/i, '')
      // Strip domain prefix like "web.classplusapp.com/" or "https://domain.com/"
      .replace(/^(?:https?:\/\/)?(?:[a-z0-9-]+\.)+[a-z]{2,6}(?:\/|\s+|$)/i, '')
      .replace(/[/\\]+/g, ' ')
      .replace(/_/g, ' ')
      .replace(/[<>:"|?*\x00-\x1f]/g, '')
      .replace(/\s+/g, ' ')
      .trim();
  };

  const cleanPageTitle = cleanTitleString(item.metaTitle || pageTitle);
  const platformTitle = (item.source === 'instagram' || item.source === 'youtube' || item.source === 'vimeo')
    ? cleanTitleString(item.title || item.filename)
    : cleanTitleString(item.title);
  const dispFilename = cleanTitleString(item.contentDispositionFilename);

  // VDH Mn() priority:
  // 1. User explicit rename (customFilename)
  // 2. Semantic media title (YouTube/Vimeo/Instagram title or Content-Disposition meaningful name)
  // 3. Clean tab/meta title (from meta[property*=':title'] / og:title / document.title)
  // 4. Meaningful non-hash sniffed filename
  if (item.customFilename && item.customFilename.trim()) {
    name = item.customFilename.trim();
  } else if (platformTitle && !isGeneric(platformTitle)) {
    name = platformTitle;
  } else if (dispFilename && !isGeneric(dispFilename)) {
    name = dispFilename;
  } else if (cleanPageTitle && !isGeneric(cleanPageTitle)) {
    name = cleanPageTitle;
  } else if (item.filename && !isGeneric(item.filename)) {
    name = item.filename;
  }

  // Fallback to URL-based name
  if (!name) {
    try {
      const urlObj = new URL(item.url);
      const pathParts = urlObj.pathname.split('/').filter(Boolean);
      name = pathParts[pathParts.length - 1] || urlObj.hostname;
      name = decodeURIComponent(name.replace(/\.[^.]+$/, ''));
    } catch {
      name = item.filename || 'media';
    }
  }

  // Add quality info
  const ytQualitySelect = document.getElementById(`ytquality-${item.id}`);
  const qualityIdx = document.getElementById(`quality-${item.id}`)?.value;
  let quality = '';
  if (ytQualitySelect && ytQualitySelect.value) {
    const selOpt = ytQualitySelect.options[ytQualitySelect.selectedIndex];
    const lblMatch = selOpt?.textContent?.match(/(\d+p)/i);
    quality = lblMatch ? lblMatch[1] : `${ytQualitySelect.value}p`;
  } else if (item.variants && item.variants.length > 0) {
    const idx = qualityIdx ? parseInt(qualityIdx) : 0;
    const v = item.variants[idx];
    if (v?.height && v.height > 0) quality = `${v.height}p`;
    else if (v?.resolution && v.resolution !== '0x0') quality = v.resolution;
  }
  if (quality === '0x0' || quality === '0p') {
    quality = '';
  }

  // Determine extension
  let ext = '.mp4';
  if (item.type === 'audio') ext = '.m4a';
  else if (item.type === 'subtitle') ext = '.vtt';
  else if (item.mimeType?.includes('webm')) ext = '.webm';

  // For YouTube downloads, dynamically determine extension based on selected format
  if (item.source === 'youtube') {
    const ytQualitySelect = document.getElementById(`ytquality-${item.id}`);
    const ytQuality = ytQualitySelect ? parseInt(ytQualitySelect.value) : 1080;
    
    if (item.rawAdaptiveFormats && item.rawAdaptiveFormats.length > 0) {
      const webmFmt = item.rawAdaptiveFormats.find(f => f.height === ytQuality && f.mimeType?.includes('video/webm'));
      const mp4Fmt = item.rawAdaptiveFormats.find(f => f.height === ytQuality && f.mimeType?.includes('video/mp4'));
      if (webmFmt && !mp4Fmt) {
        ext = '.mkv';
      }
    }
  }

  // Strip existing extension if any to avoid duplicate extensions (including .m3u8, .mpd)
  name = name.replace(/\.(mp4|webm|mkv|ts|m4s|m4a|mp3|vtt|srt|m3u8|mpd)$/i, '');

  // Strip duplicate trailing resolution/quality tag if already present in title
  if (quality) {
    const qualEscaped = quality.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    name = name.replace(new RegExp(`\\s*[(_-]*${qualEscaped}[)]*\\s*$`, 'i'), '');
  }

  // Clean name: strip unpaired surrogates & invisible/bidi chars, normalize NFC, remove illegal filesystem chars
  name = String(name)
    .replace(/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/g, '')
    .replace(/[\x00-\x1f\x7f-\x9f\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\uFFF0-\uFFFF]/g, '')
    .normalize('NFC')
    .replace(/[/\\_]+/g, ' ')
    .replace(/&/g, 'and')
    .replace(/[<>:"|?*]/g, '')
    .replace(/\.{2,}/g, ' ')
    .replace(/\s+\./g, '.')
    .replace(/\.\s+/g, ' ')
    .replace(/\s+/g, ' ')
    .replace(/^[\s.]+|[\s.]+$/g, '');

  // Sanitize Windows reserved names
  const reservedRegex = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])$/i;
  if (!name || reservedRegex.test(name)) {
    name = name ? `${name}_media` : 'download';
  }

  const suffix = quality ? ` (${quality})` : '';
  const totalExtLen = suffix.length + ext.length;
  const maxNameChars = Math.max(12, 80 - totalExtLen);
  const nameChars = Array.from(name);
  if (nameChars.length > maxNameChars) {
    name = nameChars.slice(0, maxNameChars).join('').replace(/^[\s.]+|[\s.]+$/g, '');
  }

  return sanitizeFilename(`${name}${suffix}${ext}`, ext);
}

// ─── Download Handlers ──────────────────────────────────────────────
function setCardDownloadStarting(itemId, label = 'Starting download...') {
  const entry = {
    itemId,
    status: 'downloading',
    percent: 0,
    statusLabel: label,
    speedLabel: ''
  };
  activeDownloads.set(itemId, entry);
  activeDownloads.set(String(itemId), entry);

  const progressEl = document.getElementById(`progress-${itemId}`);
  const fillEl = document.getElementById(`progressFill-${itemId}`);
  const statusEl = document.getElementById(`progressStatus-${itemId}`);
  const percentEl = document.getElementById(`progressPercent-${itemId}`);
  const dlBtn = document.getElementById(`dl-${itemId}`);
  const muxBtn = document.getElementById(`mux-${itemId}`);
  const ytdlpBtn = document.getElementById(`ytdlp-${itemId}`);
  const audioBtn = document.getElementById(`audioBtn-${itemId}`);

  if (progressEl) progressEl.classList.add('active');
  if (dlBtn) dlBtn.disabled = true;
  if (muxBtn) muxBtn.disabled = true;
  if (ytdlpBtn) ytdlpBtn.disabled = true;
  if (audioBtn) audioBtn.disabled = true;
  if (fillEl) fillEl.style.width = '0%';
  if (percentEl) percentEl.textContent = '0%';
  if (statusEl) statusEl.textContent = label;
}

function getItemEligibility(item) {
  if (item?.eligibility && item.eligibility.state) {
    return item.eligibility;
  }
  const method = String(item?.encryptionMethod || '').toUpperCase();
  const isDrm = Boolean(
    item?.isProtected ||
    method.includes('SAMPLE-AES') ||
    method.includes('CENC') ||
    method.includes('WIDEVINE') ||
    method.includes('PLAYREADY') ||
    method.includes('FAIRPLAY')
  );
  if (isDrm) {
    return {
      state: 'DRM_PROTECTED',
      allowDownload: true,
      showWarning: true,
      warning: 'DRM-protected stream — download allowed with caution; output may be encrypted.'
    };
  }
  const isStream = item?.streamType === 'hls' || item?.streamType === 'dash' || item?.streamType === 'mux';
  if (item?.isEncrypted || (isStream && !item?.parsed)) {
    return {
      state: 'UNKNOWN',
      allowDownload: true,
      showWarning: true,
      warning: item?.isEncrypted
        ? 'Encrypted stream (key/protection unverified) — download allowed with caution.'
        : 'Protection status unverified — download allowed with caution.'
    };
  }
  return { state: 'CLEAR', allowDownload: true, showWarning: false, warning: null };
}

async function handleDownload(item) {
  const eligibility = getItemEligibility(item);
  if (eligibility.showWarning) {
    showToast(`⚠️ ${eligibility.warning}`);
  }

  // YouTube videos — use dedicated background YouTube pipeline
  if (item.source === 'youtube' || (item.url && (item.url.includes('youtube.com') || item.url.includes('googlevideo.com')))) {
    await handleYouTubeDownload(item);
    return;
  }

  const hasAudioRenditions = Array.isArray(item.audioRenditions) && item.audioRenditions.some(a =>
    a && (a.url || a.uri || a.initUrl || (Array.isArray(a.segments) && a.segments.length > 0))
  );

  // If HLS/DASH/Instagram stream has separate audio renditions, behave like Mux unless a genuine combined progressive MP4 was chosen
  if (hasAudioRenditions) {
    const qualitySelect = document.getElementById(`quality-${item.id}`);
    const qualityIndex = qualitySelect ? parseInt(qualitySelect.value, 10) : 0;
    const variant = item.variants?.[qualityIndex] || item.variants?.[0];
    const height = variant?.height;
    const { embedMkv, subIndices, audioIndices } = getMkvMuxOptions(item);
    const wantsCustomMux = Boolean(embedMkv || subIndices.length > 0 || audioIndices.length > 1);
    const isProgressiveDirect = Boolean(variant?.isDirect && !variant?.isDash && variant?.url);
    const directProgressiveUrl = !variant?.isDash && item.directMp4Urls && height ? item.directMp4Urls[height] : null;

    if (!wantsCustomMux && (isProgressiveDirect || (item.source !== 'instagram' && directProgressiveUrl))) {
      const filename = getSmartName(item);
      chrome.runtime.sendMessage({ type: 'DOWNLOAD_DIRECT', url: isProgressiveDirect ? variant.url : directProgressiveUrl, filename });
      showToast('Downloading direct MP4...');
      return;
    }
    await handleMuxDownload(item);
    return;
  }

  // Instagram reels & videos without separate audio renditions — progressive direct or DASH mux fallback
  if (item.source === 'instagram') {
    const qualitySelect = document.getElementById(`quality-${item.id}`);
    const qualityIndex = qualitySelect ? parseInt(qualitySelect.value, 10) : 0;
    const selectedVariant = item.variants?.[qualityIndex] || item.variants?.[0];
    const filename = getSmartName(item);

    if (selectedVariant && selectedVariant.isDash) {
      await handleMuxDownload(item);
      return;
    }

    const downloadUrl = selectedVariant?.url || getSelectedUrl(item) || item.url;
    chrome.runtime.sendMessage({ type: 'DOWNLOAD_DIRECT', url: downloadUrl, filename });
    showToast('Downloading Instagram Reel...');
    return;
  }

  if (item.streamType === 'direct') {
    // Direct download
    const filename = getSmartName(item);
    chrome.runtime.sendMessage({ type: 'DOWNLOAD_DIRECT', url: getSelectedUrl(item), filename });
    showToast('Download started');
    return;
  }

  // Streaming download — delegate to background
  const qualitySelect = document.getElementById(`quality-${item.id}`);
  const qualityIndex = qualitySelect ? parseInt(qualitySelect.value) : 0;
  const { embedMkv, subIndices, audioIndices } = getMkvMuxOptions(item);
  let filename = getSmartName(item);

  if (!embedMkv) {
    downloadSubtitles(item, filename);
  } else {
    filename = filename.replace(/\.[^.]+$/, '') + '.mkv';
  }

  setCardDownloadStarting(item.id, 'Starting stream download...');

  chrome.runtime.sendMessage({
    type: 'START_DOWNLOAD',
    itemId: item.id,
    item,
    downloadType: 'stream',
    options: { filename, qualityIndex, embedMkv, subIndices, audioIndices }
  });
}

function getMkvMuxOptions(item) {
  const subIndices = [];
  const subLangs = [];
  if (Array.isArray(item.subtitles)) {
    for (let i = 0; i < item.subtitles.length; i++) {
      const cb = document.getElementById(`sub-${item.id}-${i}`);
      if (cb?.checked) {
        subIndices.push(i);
        const l = item.subtitles[i]?.language;
        if (l && l !== 'und' && !subLangs.includes(l)) subLangs.push(l);
      }
    }
  }
  const embedCheckbox = document.getElementById(`embedMkv-${item.id}`);
  const audioIndices = [];
  if (Array.isArray(item.audioRenditions) && item.audioRenditions.length > 0) {
    for (let i = 0; i < item.audioRenditions.length; i++) {
      const acb = document.getElementById(`audio-${item.id}-${i}`);
      if (acb?.checked) audioIndices.push(i);
    }
    if (audioIndices.length === 0) {
      const defIdx = Math.max(0, item.audioRenditions.findIndex(a => a.isDefault));
      audioIndices.push(defIdx);
    }
  } else {
    const audioSelect = document.getElementById(`audio-${item.id}`);
    const singleAudioIdx = audioSelect ? parseInt(audioSelect.value, 10) : 0;
    audioIndices.push(!isNaN(singleAudioIdx) ? singleAudioIdx : 0);
  }

  const allAudio = Boolean(item.audioRenditions?.length > 1 && audioIndices.length === item.audioRenditions.length);
  const wantsMultiAudio = Boolean(audioIndices.length > 1);
  const audioIndex = audioIndices[0] || 0;

  const audioLangs = [];
  let audioTrackId = null;
  if (Array.isArray(item.audioRenditions) && item.audioRenditions.length > 0) {
    for (const aIdx of audioIndices) {
      const r = item.audioRenditions[aIdx];
      if (r?.language && r.language !== 'und' && !audioLangs.includes(r.language)) {
        audioLangs.push(r.language);
      }
    }
    if (audioIndices.length === 1) {
      audioTrackId = item.audioRenditions[audioIndex]?.id || null;
    }
  }

  const wantsEmbedSubs = Boolean(embedCheckbox?.checked && subIndices.length > 0);
  const embedMkv = Boolean(wantsEmbedSubs || wantsMultiAudio);
  return { embedMkv, wantsEmbedSubs, subIndices, subLangs, audioIndices, audioIndex, audioLangs, audioTrackId, allAudio };
}

function getSelectedQualityOptions(item) {
  const ytQualitySelect = document.getElementById(`ytquality-${item.id}`);
  const variantSelect = document.getElementById(`quality-${item.id}`);
  let ytQuality = null;
  let qualityIndex = 0;

  if (ytQualitySelect && ytQualitySelect.value) {
    ytQuality = String(ytQualitySelect.value);
  }
  if (variantSelect && variantSelect.value !== '') {
    const idx = parseInt(variantSelect.value, 10);
    if (!isNaN(idx)) {
      qualityIndex = idx;
      const variant = item.variants?.[idx];
      if (!ytQuality && variant) {
        const h = variant.height || (String(variant.label || '').match(/(\d+)p/i)?.[1]);
        if (h) ytQuality = String(h);
      }
    }
  }
  return { ytQuality, qualityIndex };
}

async function handleYouTubeDownload(item) {
  const ytQuality = getSelectedQualityOptions(item).ytQuality || '1080';
  const { embedMkv, subIndices, subLangs, audioIndices, audioLangs, audioTrackId } = getMkvMuxOptions(item);
  const audioIndex = audioIndices[0] || 0;
  let filename = getSmartName(item);
  if (embedMkv) {
    filename = filename.replace(/\.[^.]+$/, '') + '.mkv';
  } else {
    downloadSubtitles(item, filename);
  }
  setCardDownloadStarting(item.id, 'Starting YouTube download...');

  chrome.runtime.sendMessage({
    type: 'START_DOWNLOAD',
    itemId: item.id,
    item,
    downloadType: 'youtube',
    options: { filename, ytQuality, embedMkv, subIndices, subLangs, audioIndices, audioIndex, audioLangs, audioTrackId }
  });
}

async function handleYouTubeMux(item) {
  const ytQuality = getSelectedQualityOptions(item).ytQuality || '1080';
  const { embedMkv, subIndices, subLangs, audioIndices, audioLangs, audioTrackId } = getMkvMuxOptions(item);
  const audioIndex = audioIndices[0] || 0;
  let filename = getSmartName(item);
  if (embedMkv) {
    filename = filename.replace(/\.[^.]+$/, '') + '.mkv';
  }

  setCardDownloadStarting(item.id, 'Starting YouTube mux...');

  chrome.runtime.sendMessage({
    type: 'START_DOWNLOAD',
    itemId: item.id,
    item,
    downloadType: 'youtube',
    options: {
      filename,
      ytQuality,
      forceMux: true,
      embedMkv,
      subIndices,
      subLangs,
      audioIndices,
      audioIndex,
      audioLangs,
      audioTrackId
    }
  });
}

async function handleMuxDownload(item) {
  const eligibility = getItemEligibility(item);
  if (eligibility.showWarning) {
    showToast(`⚠️ ${eligibility.warning}`);
  }

  // YouTube items — route through dedicated YouTube muxing pipeline
  if (item.source === 'youtube' || (item.url && (item.url.includes('youtube.com') || item.url.includes('googlevideo.com')))) {
    return handleYouTubeMux(item);
  }

  const qualitySelect = document.getElementById(`quality-${item.id}`);
  const qualityIndex = qualitySelect ? parseInt(qualitySelect.value) : 0;
  const { embedMkv, subIndices, audioIndices, audioIndex } = getMkvMuxOptions(item);
  let filename = getSmartName(item);

  if (!embedMkv) {
    downloadSubtitles(item, filename);
  } else {
    filename = filename.replace(/\.[^.]+$/, '') + '.mkv';
  }

  setCardDownloadStarting(item.id, 'Starting mux download...');

  chrome.runtime.sendMessage({
    type: 'START_DOWNLOAD',
    itemId: item.id,
    item,
    downloadType: 'mux',
    options: { filename, qualityIndex, audioIndex, embedMkv, subIndices, audioIndices }
  });
}

async function handleAudioOnlyDownload(item) {
  const eligibility = getItemEligibility(item);
  if (eligibility.showWarning) {
    showToast(`⚠️ ${eligibility.warning}`);
  }

  const qualitySelect = document.getElementById(`quality-${item.id}`);
  const qualityIndex = qualitySelect ? parseInt(qualitySelect.value, 10) : 0;
  const { audioIndex, audioLangs, audioTrackId } = getMkvMuxOptions(item);

  // Strip video resolution tags like "(976p)" from audio-only filename
  const rawName = getSmartName(item)
    .replace(/\s*\(\d{3,4}p(?:\s*·[^)]+)?\)(?=\.[^.]+$)/i, '')
    .replace(/\.[^.]+$/, '');
  const filename = `${rawName || 'audio'}.m4a`;

  setCardDownloadStarting(item.id, 'Extracting audio only...');

  chrome.runtime.sendMessage({
    type: 'START_DOWNLOAD',
    itemId: item.id,
    item,
    downloadType: 'audio',
    options: {
      filename,
      audioOnly: true,
      qualityIndex: isNaN(qualityIndex) ? 0 : qualityIndex,
      audioIndex,
      audioLangs,
      audioTrackId,
      thumbnailUrl: item.thumbnail || (item.source === 'youtube' && item.youtubeId ? `https://i.ytimg.com/vi/${item.youtubeId}/hqdefault.jpg` : pageThumbnail) || null
    }
  });
}

// ─── Subtitle Auto-Downloader ───────────────────────────────────────
async function downloadSubtitles(item, videoFilename) {
  if (!item.subtitles || item.subtitles.length === 0) return;

  const baseName = videoFilename.replace(/\.[^.]+$/, ''); // strip extension

  for (let i = 0; i < item.subtitles.length; i++) {
    const checkbox = document.getElementById(`sub-${item.id}-${i}`);
    if (!checkbox || !checkbox.checked) continue;

    const sub = item.subtitles[i];
    try {
      let subBlob;
      let ext = sub.format || 'vtt';

      if (sub.url.includes('.m3u8')) {
        // Fetch segmented VTT
        const m3u8Resp = await fetch(sub.url);
        if (!m3u8Resp.ok) continue;
        const text = await m3u8Resp.text();
        const lines = text.split(/\r?\n/);
        const segmentUrls = [];
        let baseUrl = sub.url.substring(0, sub.url.lastIndexOf('/') + 1);
        for (const line of lines) {
          if (line && !line.startsWith('#')) {
            segmentUrls.push(line.startsWith('http') ? line : baseUrl + line);
          }
        }
        
        let fullVtt = 'WEBVTT\n\n';
        for (const segUrl of segmentUrls) {
          const segResp = await fetch(segUrl);
          if (!segResp.ok) continue;
          let segText = await segResp.text();
          // Remove WEBVTT header and X-TIMESTAMP-MAP
          segText = segText.replace(/^WEBVTT.*[\r\n]*/i, '');
          segText = segText.replace(/^X-TIMESTAMP-MAP.*[\r\n]*/im, '');
          fullVtt += segText.trim() + '\n\n';
        }
        subBlob = new Blob([fullVtt], { type: 'text/vtt' });
        ext = 'vtt';
      } else {
        const response = await fetch(sub.url);
        if (!response.ok) continue;
        subBlob = await response.blob();
      }

      const lang = sub.language || `sub${i + 1}`;
      const subFilename = `${baseName}.${lang}.${ext}`;
      triggerBlobDownload(subBlob, subFilename);
    } catch (e) {
      console.warn(`[MediaSniff] Subtitle download failed:`, e.message);
    }
  }
}

// ─── Helpers ────────────────────────────────────────────────────────
function getSelectedUrl(item) {
  const ytQualitySelect = document.getElementById(`ytquality-${item.id}`);
  if (ytQualitySelect) {
    const qVal = ytQualitySelect.value;
    if (item.directVideoUrls && item.directVideoUrls[qVal]) return item.directVideoUrls[qVal];
    if (item.directMp4Urls && item.directMp4Urls[qVal]) return item.directMp4Urls[qVal];
    if (item.directVideoUrls?.['default']) return item.directVideoUrls['default'];
  }
  if (item.directVideoUrls) {
    const firstVal = Object.values(item.directVideoUrls)[0];
    if (firstVal) return firstVal;
  }
  const qualitySelect = document.getElementById(`quality-${item.id}`);
  if (qualitySelect) {
    const val = qualitySelect.value;
    if (item.directMp4Urls && item.directMp4Urls[val]) {
      return item.directMp4Urls[val];
    }
    const idx = parseInt(val);
    if (!isNaN(idx)) {
      if (item.variants && item.variants[idx]?.url) return item.variants[idx].url;
      if (item.availableQualities && item.availableQualities[idx]?.url) return item.availableQualities[idx].url;
    }
  }
  if (item.videoUrl) return item.videoUrl;
  if (item.availableQualities && item.availableQualities[0]?.url) {
    return item.availableQualities[0].url;
  }
  if (item.variants && item.variants[0]?.url) {
    return item.variants[0].url;
  }
  return item.url;
}

function truncateUrl(url) {
  try {
    const u = new URL(url);
    let path = u.pathname;
    if (path.length > 50) path = '...' + path.slice(-47);
    return u.hostname + path;
  } catch { return url.slice(0, 60); }
}

function formatDuration(seconds) {
  if (!seconds) return '';
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = Math.floor(seconds % 60);
  if (h > 0) return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  return `${m}:${String(s).padStart(2, '0')}`;
}

function escHtml(s) {
  const d = document.createElement('div');
  d.textContent = s == null ? '' : String(s);
  return d.innerHTML;
}

function escAttr(s) {
  return String(s == null ? '' : s)
    .replace(/&/g, '&amp;')
    .replace(/"/g, '&quot;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;');
}

let toastTimer;
function showToast(message) {
  toastEl.textContent = message;
  toastEl.classList.add('visible');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toastEl.classList.remove('visible'), 2500);
}

// Reliable blob download with proper filename — works for any size
function triggerBlobDownload(blob, filename) {
  const reader = new FileReader();
  reader.onload = () => {
    chrome.runtime.sendMessage({
      type: 'DOWNLOAD_BLOB',
      dataUrl: reader.result,
      filename: sanitizeFilename(filename)
    }).catch(() => {});
  };
  reader.readAsDataURL(blob);
}

function sanitizeFilename(rawName, fallbackExt = '.mp4') {
  if (!rawName || typeof rawName !== 'string') {
    return fallbackExt ? `download${fallbackExt.startsWith('.') ? fallbackExt : '.' + fallbackExt}` : 'download.mp4';
  }

  // Strip unpaired UTF-16 surrogates & invisible/bidi chars before NFC normalization
  const cleanedRaw = rawName
    .replace(/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/g, '')
    .replace(/[\x00-\x1f\x7f-\x9f\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\uFFF0-\uFFFF]/g, '');

  // Trim whitespace and trailing dots from input
  const raw = cleanedRaw.normalize('NFC').trim().replace(/^[\s.]+|[\s.]+$/g, '');
  if (!raw) {
    return fallbackExt ? `download${fallbackExt.startsWith('.') ? fallbackExt : '.' + fallbackExt}` : 'download.mp4';
  }

  let ext = '';
  let stem = raw;

  // Match known media/subtitle extensions or generic 2-5 letter extension
  const extMatch = stem.match(/\.(mp4|webm|m4a|mkv|ts|m4s|mp3|vtt|srt|aac|flv)$/i)
    || stem.match(/\.([a-zA-Z0-9]{2,5})$/i);

  if (extMatch) {
    ext = extMatch[0].toLowerCase();
    stem = stem.slice(0, -extMatch[0].length);
  } else if (fallbackExt) {
    ext = fallbackExt.startsWith('.') ? fallbackExt.toLowerCase() : '.' + fallbackExt.toLowerCase();
  }

  // Sanitize the stem
  let cleanStem = stem
    .replace(/_/g, ' ')
    .replace(/&/g, 'and')
    .replace(/[<>:"/\\|?*\x00-\x1f\x7f-\x9f]/g, '')
    .replace(/\.{2,}/g, ' ')
    .replace(/\s+\./g, '.')
    .replace(/\.\s+/g, ' ')
    .replace(/\s+/g, ' ')
    .replace(/^[\s.]+|[\s.]+$/g, '');

  const reservedRegex = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])$/i;
  if (!cleanStem || reservedRegex.test(cleanStem)) {
    cleanStem = cleanStem ? `${cleanStem}_media` : 'download';
  }

  // Slice by Unicode code points so surrogate pairs (emojis) are never split in half
  const stemChars = Array.from(cleanStem);
  if (stemChars.length > 120) {
    cleanStem = stemChars.slice(0, 120).join('').replace(/^[\s.]+|[\s.]+$/g, '');
  }

  if (!cleanStem) {
    cleanStem = 'download';
  }

  return `${cleanStem}${ext}`;
}

// ─── YouTube Playlist Batch Downloader ──────────────────────────────
function extractPlaylistIdFromUrl(rawUrl) {
  if (!rawUrl || typeof rawUrl !== 'string') return null;
  try {
    const u = new URL(rawUrl);
    const host = u.hostname.toLowerCase();
    if (!host.includes('youtube.com') && !host.includes('youtu.be') && !host.includes('youtube-nocookie.com')) {
      return null;
    }
    const listId = u.searchParams.get('list');
    if (listId && /^[a-zA-Z0-9_-]{4,}$/.test(listId)) return listId;
  } catch (_) {}
  const m = String(rawUrl).match(/[?&]list=([a-zA-Z0-9_-]{4,})/);
  return m ? m[1] : null;
}

function updatePlaylistBannerState() {
  const hasDetected = Boolean(detectedPlaylistId);
  const showPlaylistTab = Boolean(hasDetected || loadedPlaylist?.videos?.length || currentPopupView === 'playlist');
  if (tabPlaylistBtn) tabPlaylistBtn.classList.toggle('hidden', !showPlaylistTab);
  if (playlistDot) playlistDot.classList.toggle('hidden', !hasDetected);
  if (!showPlaylistTab && currentPopupView === 'playlist') {
    setActivePopupView('media');
  }
}

function setActivePopupView(view) {
  currentPopupView = view;
  if (settingsPanel) settingsPanel.classList.remove('open');
  if (settingsBtn) settingsBtn.classList.remove('active');

  if (tabMediaBtn) tabMediaBtn.classList.toggle('active', view === 'media');
  if (tabPlaylistBtn) tabPlaylistBtn.classList.toggle('active', view === 'playlist');
  if (tabDownloadsBtn) tabDownloadsBtn.classList.toggle('active', view === 'downloads');

  if (mainMediaView) mainMediaView.classList.toggle('hidden', view !== 'media');
  if (playlistView) playlistView.classList.toggle('hidden', view !== 'playlist');
  if (downloadsView) downloadsView.classList.toggle('hidden', view !== 'downloads');
}

function openPlaylistView(initialUrl = '') {
  setActivePopupView('playlist');

  const candidateUrl = extractPlaylistIdFromUrl(initialUrl)
    ? initialUrl
    : (detectedPlaylistUrl || '');
  if (playlistUrlInput && candidateUrl) {
    playlistUrlInput.value = candidateUrl;
  }

  const targetListId = extractPlaylistIdFromUrl(candidateUrl);
  if (targetListId && loadedPlaylist?.playlistId === targetListId && loadedPlaylist.videos?.length > 0) {
    renderPlaylistLoadedState();
    return;
  }
  if (targetListId) {
    loadPlaylistFromUrl(candidateUrl);
  } else {
    if (playlistMetaBar) playlistMetaBar.classList.add('hidden');
    if (playlistLoadedBody) playlistLoadedBody.classList.add('hidden');
    if (playlistError) playlistError.classList.add('hidden');
  }
}

function closePlaylistView() {
  setActivePopupView('media');
}

async function loadPlaylistFromUrl(url) {
  if (!extractPlaylistIdFromUrl(url)) {
    if (playlistError) {
      playlistError.textContent = 'Enter a valid YouTube playlist URL containing ?list=...';
      playlistError.classList.remove('hidden');
    }
    return;
  }

  if (playlistError) playlistError.classList.add('hidden');
  if (playlistLoadedBody) playlistLoadedBody.classList.add('hidden');
  if (playlistLoading) playlistLoading.classList.remove('hidden');
  if (loadPlaylistBtn) loadPlaylistBtn.disabled = true;

  try {
    const resp = await chrome.runtime.sendMessage({
      type: 'FETCH_PLAYLIST',
      playlistUrl: url,
      tabId: currentTabId
    });
    if (!resp?.ok || !resp.playlist?.videos?.length) {
      throw new Error(resp?.error || 'Could not load playlist videos.');
    }
    loadedPlaylist = resp.playlist;
    playlistSelectedIds = new Set(loadedPlaylist.videos.map(v => v.videoId));
    if (playlistFilterInput) playlistFilterInput.value = '';
    renderPlaylistLoadedState();
  } catch (err) {
    if (playlistError) {
      playlistError.textContent = err?.message || 'Failed to load playlist.';
      playlistError.classList.remove('hidden');
    }
  } finally {
    if (playlistLoading) playlistLoading.classList.add('hidden');
    if (loadPlaylistBtn) loadPlaylistBtn.disabled = false;
  }
}

function getFilteredPlaylistVideos() {
  if (!loadedPlaylist?.videos) return [];
  const q = (playlistFilterInput?.value || '').trim().toLowerCase();
  if (!q) return loadedPlaylist.videos;
  return loadedPlaylist.videos.filter(v =>
    (v.title && v.title.toLowerCase().includes(q)) ||
    (v.channel && v.channel.toLowerCase().includes(q))
  );
}

function renderPlaylistLoadedState() {
  if (!loadedPlaylist) return;
  if (playlistMetaBar) playlistMetaBar.classList.remove('hidden');
  if (playlistViewTitle) playlistViewTitle.textContent = loadedPlaylist.title || 'YouTube Playlist';
  renderPlaylistVideos();
  updatePlaylistFormatUI();
  if (playlistLoadedBody) playlistLoadedBody.classList.remove('hidden');
}

function renderPlaylistVideos() {
  if (!loadedPlaylist || !playlistVideoList) return;
  const filtered = getFilteredPlaylistVideos();
  const totalCount = loadedPlaylist.videos.length;
  const selCount = loadedPlaylist.videos.filter(v => playlistSelectedIds.has(v.videoId)).length;

  if (playlistViewSub) {
    const authorPrefix = loadedPlaylist.author ? `${loadedPlaylist.author} · ` : '';
    playlistViewSub.textContent = `${authorPrefix}${selCount} of ${totalCount} selected`;
  }
  if (playlistSelCount) {
    playlistSelCount.textContent = `${selCount} of ${totalCount} selected`;
  }

  playlistVideoList.innerHTML = '';
  if (filtered.length === 0) {
    const emptyDiv = document.createElement('div');
    emptyDiv.style.cssText = 'padding: 18px; text-align: center; font-size: 11.5px; color: var(--text-muted);';
    emptyDiv.textContent = 'No matching videos in this playlist.';
    playlistVideoList.appendChild(emptyDiv);
  } else {
    for (const item of filtered) {
      const row = document.createElement('label');
      row.className = 'pl-video-row';
      const checked = playlistSelectedIds.has(item.videoId);
      const durText = item.durationSec > 0 ? formatDuration(item.durationSec) : '';
      row.innerHTML = `
        <input type="checkbox" ${checked ? 'checked' : ''} data-vid="${escAttr(item.videoId)}">
        <div class="pl-thumb-box">
          <img src="${escAttr(item.thumbnailUrl || '')}" alt="" loading="lazy">
          ${durText ? `<span class="pl-dur-tag">${escHtml(durText)}</span>` : ''}
        </div>
        <div class="pl-video-meta">
          <div class="pl-video-title" title="${escAttr(item.title)}">${item.index}. ${escHtml(item.title)}</div>
          ${item.channel ? `<div class="pl-video-chan">${escHtml(item.channel)}</div>` : ''}
        </div>
      `;
      const cb = row.querySelector('input[type="checkbox"]');
      cb.addEventListener('change', () => {
        if (cb.checked) playlistSelectedIds.add(item.videoId);
        else playlistSelectedIds.delete(item.videoId);
        const newSel = loadedPlaylist.videos.filter(v => playlistSelectedIds.has(v.videoId)).length;
        if (playlistSelCount) playlistSelCount.textContent = `${newSel} of ${totalCount} selected`;
        if (playlistViewSub) {
          const authorPrefix = loadedPlaylist.author ? `${loadedPlaylist.author} · ` : '';
          playlistViewSub.textContent = `${authorPrefix}${newSel} of ${totalCount} selected`;
        }
        updatePlaylistFormatUI();
      });
      playlistVideoList.appendChild(row);
    }
  }
  updatePlaylistFormatUI();
}

function updatePlaylistFormatUI() {
  if (playlistFormatPills) {
    for (const btn of playlistFormatPills.querySelectorAll('.pl-pill')) {
      const isAudio = btn.dataset.mode === 'audio';
      const active = isAudio
        ? (playlistBatchState.mode === 'audio' && btn.dataset.ext === playlistBatchState.audioExt)
        : (playlistBatchState.mode === 'video' && parseInt(btn.dataset.height, 10) === playlistBatchState.height);
      btn.classList.toggle('active', active);
    }
  }
  if (playlistMkvWrap) {
    playlistMkvWrap.classList.toggle('hidden', playlistBatchState.mode === 'audio');
  }
  if (playlistMkvCheck) {
    playlistMkvCheck.checked = Boolean(playlistBatchState.embedMkv);
  }
  if (playlistEngineBtn) {
    playlistEngineBtn.classList.toggle('active', playlistBatchState.useYtDlp);
    playlistEngineBtn.textContent = playlistBatchState.useYtDlp
      ? 'Engine: yt-dlp (coapp)'
      : 'Engine: In-Browser';
  }
  if (queuePlaylistBtn) {
    const selCount = loadedPlaylist?.videos
      ? loadedPlaylist.videos.filter(v => playlistSelectedIds.has(v.videoId)).length
      : 0;
    queuePlaylistBtn.disabled = selCount === 0;
    if (streamPlaylistBtn) streamPlaylistBtn.disabled = selCount === 0;
    if (playlistBatchState.mode === 'audio') {
      queuePlaylistBtn.textContent = `Download ${selCount} (${playlistBatchState.audioExt.toUpperCase()})`;
    } else {
      const mkvSuffix = playlistBatchState.embedMkv ? ' MKV' : '';
      queuePlaylistBtn.textContent = `Download ${selCount} (${playlistBatchState.height}p${mkvSuffix})`;
    }
  }
}

async function handleStreamPlaylistToDisk() {
  if (!loadedPlaylist?.videos?.length) return;
  const selectedVideos = loadedPlaylist.videos.filter(v => playlistSelectedIds.has(v.videoId));
  if (selectedVideos.length === 0) {
    showToast('Select at least one video');
    return;
  }

  const batchKey = `pl_s2d_${Date.now()}`;
  await chrome.storage.local.set({
    [batchKey]: {
      playlist: {
        playlistId: loadedPlaylist.playlistId,
        url: loadedPlaylist.url,
        title: loadedPlaylist.title,
        author: loadedPlaylist.author
      },
      selectedVideos,
      options: {
        qualityHeight: playlistBatchState.height,
        isAudioOnly: playlistBatchState.mode === 'audio',
        audioExt: playlistBatchState.audioExt === 'mp3' ? 'm4a' : playlistBatchState.audioExt,
        embedMkv: playlistBatchState.embedMkv,
        concurrency: currentParallelPref
      }
    }
  });
  const url = chrome.runtime.getURL(`downloader.html?mode=playlist&batchKey=${encodeURIComponent(batchKey)}`);
  chrome.tabs.create({ url });
}

async function handleQueuePlaylistBatch() {
  if (!loadedPlaylist?.videos?.length) return;
  const selectedVideos = loadedPlaylist.videos.filter(v => playlistSelectedIds.has(v.videoId));
  if (selectedVideos.length === 0) {
    showToast('Select at least one video');
    return;
  }

  if (playlistBatchState.useYtDlp) {
    const pingResp = await chrome.runtime.sendMessage({ type: 'NATIVE_PING' }).catch(() => null);
    if (!pingResp?.available) {
      showToast('coapp is not connected — switch Engine to In-Browser or install coapp');
      return;
    }
  }

  const resp = await chrome.runtime.sendMessage({
    type: 'START_PLAYLIST_BATCH',
    playlist: {
      playlistId: loadedPlaylist.playlistId,
      url: loadedPlaylist.url,
      title: loadedPlaylist.title,
      author: loadedPlaylist.author
    },
    selectedVideos,
    options: {
      qualityHeight: playlistBatchState.height,
      isAudioOnly: playlistBatchState.mode === 'audio',
      audioExt: playlistBatchState.audioExt,
      embedMkv: playlistBatchState.embedMkv,
      useYtDlp: playlistBatchState.useYtDlp,
      concurrency: currentParallelPref
    }
  }).catch(() => null);

  if (resp?.ok) {
    if (resp.batch) renderBatchState(resp.batch);
    updateDownloadsBadge();
    setActivePopupView('downloads');
    showToast(`Queued ${selectedVideos.length} item${selectedVideos.length === 1 ? '' : 's'} (${currentParallelPref}× parallel)`);
  } else {
    showToast(resp?.error || 'Failed to queue playlist batch');
  }
}

function applyFullDownloadState(dlState) {
  if (!dlState) return;
  if (dlState.batch) renderBatchState(dlState.batch);
  if (Array.isArray(dlState.history)) renderDownloadHistory(dlState.history);
  updateDownloadsBadge();
}

function updateDownloadsBadge() {
  const batchActive = latestBatchSnapshot?.active ? (latestBatchSnapshot.activeCount || 0) + (latestBatchSnapshot.remaining ? 0 : 0) : 0;
  const activeBatchCount = latestBatchSnapshot?.active
    ? Math.max(1, latestBatchSnapshot.activeCount || 0)
    : 0;
  const activeHistoryCount = latestHistoryList.filter(h => h.status === 'downloading').length;
  const activeTotal = activeBatchCount + activeHistoryCount;
  const totalKnown = (latestBatchSnapshot?.total || 0) + latestHistoryList.length;

  if (downloadsBadge) {
    if (activeTotal > 0) {
      downloadsBadge.textContent = String(activeTotal);
      downloadsBadge.classList.add('is-active');
      downloadsBadge.classList.remove('hidden');
    } else if (totalKnown > 0) {
      downloadsBadge.textContent = String(totalKnown);
      downloadsBadge.classList.remove('is-active');
      downloadsBadge.classList.remove('hidden');
    } else {
      downloadsBadge.classList.add('hidden');
    }
  }

  if (downloadsEmpty) {
    const isEmpty = (!latestBatchSnapshot || latestBatchSnapshot.total === 0) && latestHistoryList.length === 0;
    downloadsEmpty.classList.toggle('hidden', !isEmpty);
  }
}

function renderBatchState(batch) {
  latestBatchSnapshot = batch || null;
  if (!batch || (!batch.active && batch.total === 0)) {
    if (dlPlaylistSection) dlPlaylistSection.classList.add('hidden');
    if (playlistQueueList) {
      playlistQueueList.innerHTML = '';
      playlistQueueList.dataset.idsSig = '';
    }
    updateDownloadsBadge();
    return;
  }

  if (dlPlaylistSection) dlPlaylistSection.classList.remove('hidden');
  if (queuePlaylistTitle) queuePlaylistTitle.textContent = batch.playlistTitle || 'Playlist Downloads';
  if (queueFolderTag) queueFolderTag.textContent = `📁 Downloads/${batch.playlistFolder || 'YouTube Playlist'}`;
  if (queuePercentTag) queuePercentTag.textContent = `${batch.overallPercent || 0}%`;
  if (queueOverallFill) queueOverallFill.style.width = `${batch.overallPercent || 0}%`;
  if (queueCountsText) {
    const parts = [`${batch.completed || 0}/${batch.total || 0} saved`];
    if (batch.activeCount > 0) parts.unshift(`${batch.activeCount} active`);
    if (batch.failed > 0) parts.push(`${batch.failed} failed`);
    queueCountsText.textContent = parts.join(' · ');
  }
  if (cancelBatchBtn) {
    cancelBatchBtn.textContent = batch.active ? 'Cancel All' : 'Clear';
  }
  if (retryFailedBatchBtn) {
    const failedCount = batch.failed || 0;
    retryFailedBatchBtn.classList.toggle('hidden', failedCount === 0);
    retryFailedBatchBtn.textContent = failedCount > 0 ? `↻ Retry Failed (${failedCount})` : '↻ Retry Failed';
  }

  if (!playlistQueueList || !Array.isArray(batch.items)) return;

  const idsSig = batch.items.map(i => i.itemId).join('|');
  if (playlistQueueList.dataset.idsSig !== idsSig) {
    playlistQueueList.dataset.idsSig = idsSig;
    playlistQueueList.innerHTML = '';
    for (const item of batch.items) {
      const row = document.createElement('div');
      row.className = 'pl-queue-row';
      row.id = `plq-row-${item.itemId}`;
      row.innerHTML = `
        <div class="pl-queue-top">
          <div class="pl-thumb-box">
            <img src="${escAttr(item.thumbnailUrl || '')}" alt="" loading="lazy">
            ${item.durationSec > 0 ? `<span class="pl-dur-tag">${escHtml(formatDuration(item.durationSec))}</span>` : ''}
          </div>
          <div class="pl-queue-meta">
            <div class="pl-video-title" title="${escAttr(item.title)}">${item.index}. ${escHtml(item.title)}</div>
            <div class="pl-queue-status-row">
              <span class="pl-status-badge" id="plq-badge-${escAttr(item.itemId)}"></span>
              <span class="pl-queue-detail" id="plq-detail-${escAttr(item.itemId)}"></span>
            </div>
          </div>
          <button type="button" class="pl-row-action-btn hidden" id="plq-act-${escAttr(item.itemId)}"></button>
        </div>
        <div class="progress-bar-track hidden" id="plq-track-${escAttr(item.itemId)}">
          <div class="progress-bar-fill" id="plq-fill-${escAttr(item.itemId)}"></div>
        </div>
      `;
      const actBtn = row.querySelector(`#plq-act-${CSS.escape(item.itemId)}`);
      if (actBtn) {
        actBtn.addEventListener('click', async () => {
          const act = actBtn.dataset.act;
          if (!act) return;
          if (act === 'folder') {
            await chrome.runtime.sendMessage({ type: 'SHOW_DOWNLOAD_IN_FOLDER', downloadId: actBtn.dataset.dlId || item.downloadId }).catch(() => null);
            return;
          }
          const msgType = act === 'retry' ? 'RETRY_PLAYLIST_ITEM' : 'CANCEL_PLAYLIST_ITEM';
          const r = await chrome.runtime.sendMessage({ type: msgType, itemId: item.itemId }).catch(() => null);
          if (r?.batch) renderBatchState(r.batch);
        });
      }
      playlistQueueList.appendChild(row);
    }
  }

  for (const item of batch.items) {
    const row = document.getElementById(`plq-row-${item.itemId}`);
    if (!row) continue;
    row.classList.toggle('is-active', item.status === 'downloading');

    const pct = Math.max(0, Math.min(100, Number(item.percent) || 0));
    const statusText = item.status === 'complete'
      ? 'Saved ✓'
      : item.status === 'failed'
        ? 'Failed'
        : item.status === 'cancelled'
          ? 'Cancelled'
          : item.status === 'downloading'
            ? `${pct}%`
            : 'Queued';
    const detailText = item.status === 'failed'
      ? (item.error || item.statusLabel || 'Download failed')
      : `${item.statusLabel || ''}${item.speedLabel ? ' · ' + item.speedLabel : ''}`;

    const badgeEl = document.getElementById(`plq-badge-${item.itemId}`);
    const detailEl = document.getElementById(`plq-detail-${item.itemId}`);
    const trackEl = document.getElementById(`plq-track-${item.itemId}`);
    const fillEl = document.getElementById(`plq-fill-${item.itemId}`);
    const actBtn = document.getElementById(`plq-act-${item.itemId}`);

    if (badgeEl) {
      badgeEl.className = `pl-status-badge ${item.status}`;
      badgeEl.textContent = statusText;
    }
    if (detailEl) {
      detailEl.textContent = detailText;
      detailEl.title = detailText;
    }
    if (trackEl && fillEl) {
      trackEl.classList.toggle('hidden', item.status !== 'downloading');
      fillEl.style.width = `${pct}%`;
    }
    if (actBtn) {
      if (item.status === 'downloading' || item.status === 'queued') {
        actBtn.className = 'pl-row-action-btn cancel';
        actBtn.dataset.act = 'cancel';
        actBtn.textContent = '✕';
        actBtn.title = 'Cancel item';
      } else if (item.status === 'failed' || item.status === 'cancelled') {
        actBtn.className = 'pl-row-action-btn';
        actBtn.dataset.act = 'retry';
        actBtn.textContent = '↻ Retry';
        actBtn.title = 'Retry item';
      } else if (item.status === 'complete' && item.downloadId) {
        actBtn.className = 'pl-row-action-btn';
        actBtn.dataset.act = 'folder';
        actBtn.dataset.dlId = String(item.downloadId);
        actBtn.textContent = '📁';
        actBtn.title = 'Show in folder';
      } else {
        actBtn.className = 'pl-row-action-btn hidden';
        actBtn.dataset.act = '';
      }
    }
  }
  updateDownloadsBadge();
}

function renderDownloadHistory(historyList) {
  latestHistoryList = Array.isArray(historyList) ? historyList : [];
  if (!dlHistorySection || !downloadHistoryList) return;

  if (latestHistoryList.length === 0) {
    dlHistorySection.classList.add('hidden');
    downloadHistoryList.innerHTML = '';
    downloadHistoryList.dataset.idsSig = '';
    updateDownloadsBadge();
    return;
  }

  dlHistorySection.classList.remove('hidden');
  const idsSig = latestHistoryList.map(h => h.itemId).join('|');
  if (downloadHistoryList.dataset.idsSig !== idsSig) {
    downloadHistoryList.dataset.idsSig = idsSig;
    downloadHistoryList.innerHTML = '';
    for (const h of latestHistoryList) {
      const row = document.createElement('div');
      row.className = 'pl-queue-row';
      row.id = `dlh-row-${h.itemId}`;
      row.innerHTML = `
        <div class="pl-queue-top">
          <div class="pl-thumb-box">
            ${h.thumbnailUrl ? `<img src="${escAttr(h.thumbnailUrl)}" alt="" loading="lazy">` : ''}
          </div>
          <div class="pl-queue-meta">
            <div class="pl-video-title" title="${escAttr(h.filename || h.title)}">${escHtml(h.title || h.filename)}</div>
            <div class="pl-queue-status-row">
              <span class="pl-status-badge" id="dlh-badge-${escAttr(h.itemId)}"></span>
              <span class="pl-queue-detail" id="dlh-detail-${escAttr(h.itemId)}"></span>
            </div>
          </div>
          <button type="button" class="pl-row-action-btn hidden" id="dlh-act-${escAttr(h.itemId)}"></button>
        </div>
        <div class="progress-bar-track hidden" id="dlh-track-${escAttr(h.itemId)}">
          <div class="progress-bar-fill" id="dlh-fill-${escAttr(h.itemId)}"></div>
        </div>
      `;
      const actBtn = row.querySelector(`#dlh-act-${CSS.escape(h.itemId)}`);
      if (actBtn) {
        actBtn.addEventListener('click', async () => {
          const act = actBtn.dataset.act;
          if (act === 'cancel') {
            await chrome.runtime.sendMessage({ type: 'CANCEL_DOWNLOAD', itemId: h.itemId }).catch(() => null);
          } else if (act === 'retry') {
            await chrome.runtime.sendMessage({ type: 'RETRY_HISTORY_ITEM', itemId: h.itemId }).catch(() => null);
          } else if (act === 'folder') {
            await chrome.runtime.sendMessage({ type: 'SHOW_DOWNLOAD_IN_FOLDER', downloadId: actBtn.dataset.dlId || h.downloadId }).catch(() => null);
          }
        });
      }
      downloadHistoryList.appendChild(row);
    }
  }

  for (const h of latestHistoryList) {
    updateSingleDownloadRowInPlace(h.itemId, h.status, h.percent, h.statusLabel, h.speedLabel, h);
  }
  updateDownloadsBadge();
}

function updateSingleDownloadRowInPlace(itemId, status, percent, statusLabel, speedLabel, itemMeta = null) {
  const meta = itemMeta || latestHistoryList.find(x => x.itemId === itemId);
  if (meta && !itemMeta) {
    meta.status = status;
    meta.percent = percent;
    meta.statusLabel = statusLabel;
    meta.speedLabel = speedLabel;
  }

  const row = document.getElementById(`dlh-row-${itemId}`);
  if (!row) return;
  row.classList.toggle('is-active', status === 'downloading');

  const pct = Math.max(0, Math.min(100, Number(percent) || 0));
  const statusText = status === 'complete'
    ? 'Saved ✓'
    : status === 'failed'
      ? 'Failed'
      : status === 'cancelled'
        ? 'Cancelled'
        : `${pct}%`;
  const detailText = `${statusLabel || ''}${speedLabel ? ' · ' + speedLabel : ''}`;

  const badgeEl = document.getElementById(`dlh-badge-${itemId}`);
  const detailEl = document.getElementById(`dlh-detail-${itemId}`);
  const trackEl = document.getElementById(`dlh-track-${itemId}`);
  const fillEl = document.getElementById(`dlh-fill-${itemId}`);
  const actBtn = document.getElementById(`dlh-act-${itemId}`);

  if (badgeEl) {
    badgeEl.className = `pl-status-badge ${status}`;
    badgeEl.textContent = statusText;
  }
  if (detailEl) {
    detailEl.textContent = detailText;
    detailEl.title = detailText;
  }
  if (trackEl && fillEl) {
    trackEl.classList.toggle('hidden', status !== 'downloading');
    fillEl.style.width = `${pct}%`;
  }
  if (actBtn) {
    if (status === 'downloading') {
      actBtn.className = 'pl-row-action-btn cancel';
      actBtn.dataset.act = 'cancel';
      actBtn.textContent = '✕';
      actBtn.title = 'Cancel download';
    } else if ((status === 'failed' || status === 'cancelled') && meta?.canRetry !== false) {
      actBtn.className = 'pl-row-action-btn';
      actBtn.dataset.act = 'retry';
      actBtn.textContent = '↻ Retry';
      actBtn.title = 'Retry download';
    } else if (status === 'complete' && meta?.downloadId) {
      actBtn.className = 'pl-row-action-btn';
      actBtn.dataset.act = 'folder';
      actBtn.dataset.dlId = String(meta.downloadId);
      actBtn.textContent = '📁';
      actBtn.title = 'Show in folder';
    } else {
      actBtn.className = 'pl-row-action-btn hidden';
      actBtn.dataset.act = '';
    }
  }
}

// ─── popup.github.update_notifier (Safe Non-Blocking GitHub Release Check) ─────
const popup = (globalThis.popup = globalThis.popup || {});
popup.github = popup.github || {};
popup.github.update_notifier = (() => {
  const REPO = 'Bssr-cmd/mediasniff';
  const RELEASES_API = `https://api.github.com/repos/${REPO}/releases/latest`;
  const RELEASES_LATEST_URL = `https://github.com/${REPO}/releases/latest`;
  const CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000;
  let initialized = false;
  let currentLatest = null;

  function parseSemverParts(v) {
    return String(v || '').replace(/^v/i, '').split(/[^\d]+/).filter(Boolean).map(n => parseInt(n, 10) || 0);
  }

  function isRemoteNewer(remoteVer, localVer) {
    const r = parseSemverParts(remoteVer);
    const l = parseSemverParts(localVer);
    const maxLen = Math.max(r.length, l.length);
    for (let i = 0; i < maxLen; i++) {
      const rv = r[i] || 0;
      const lv = l[i] || 0;
      if (rv > lv) return true;
      if (rv < lv) return false;
    }
    return false;
  }

  function getInstalledVersion() {
    try {
      return chrome.runtime?.getManifest?.().version || '1.0.9';
    } catch (_) {
      return '1.0.9';
    }
  }

  function renderBanner(release, manual) {
    const banner = document.getElementById('extUpdateBanner');
    const titleEl = document.getElementById('extUpdateTitle');
    const descEl = document.getElementById('extUpdateDesc');
    const dlBtn = document.getElementById('extDownloadUpdateBtn');
    const notesLink = document.getElementById('extReleaseNotesLink');
    const statusPill = document.getElementById('extUpdateStatusPill');
    if (!release) return;

    const installed = getInstalledVersion();
    const newer = isRemoteNewer(release.version, installed);
    if (statusPill) {
      statusPill.textContent = newer ? `New: v${release.version}` : `v${installed} ✓`;
      statusPill.classList.toggle('is-ready', !newer);
    }
    if (!newer) {
      banner?.classList.add('hidden');
      if (manual) showToast(`MediaSniff extension v${installed} is up to date`);
      return;
    }
    currentLatest = release;
    if (titleEl) titleEl.textContent = `Extension update: v${release.version} (yours v${installed})`;
    if (descEl) {
      descEl.textContent = 'Download mediasniff-chrome-extension.zip, unzip over your folder & click ↻ Reload.';
    }
    if (notesLink) notesLink.href = release.htmlUrl || RELEASES_LATEST_URL;
    if (dlBtn) {
      dlBtn.textContent = release.zipUrl ? 'Download ZIP' : 'Open Release';
    }
    banner?.classList.remove('hidden');
  }

  async function check(manual = false) {
    const statusPill = document.getElementById('extUpdateStatusPill');
    const checkBtn = document.getElementById('extCheckUpdateBtn');
    const installed = getInstalledVersion();
    try {
      if (manual && checkBtn) {
        checkBtn.disabled = true;
        checkBtn.textContent = '...';
      }
      const stored = await chrome.storage.local.get({
        extLastUpdateCheckMs: 0,
        extDismissedReleaseTag: '',
        extCachedLatestRelease: null,
      }).catch(() => ({ extLastUpdateCheckMs: 0, extDismissedReleaseTag: '', extCachedLatestRelease: null }));

      if (!manual && stored.extCachedLatestRelease && (Date.now() - stored.extLastUpdateCheckMs) < CHECK_INTERVAL_MS) {
        if (stored.extCachedLatestRelease.tagName !== stored.extDismissedReleaseTag) {
          renderBanner(stored.extCachedLatestRelease, false);
        }
        return;
      }

      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 7000);
      const resp = await fetch(RELEASES_API, {
        headers: { Accept: 'application/vnd.github+json' },
        signal: ctrl.signal,
      }).finally(() => clearTimeout(timer));

      if (!resp.ok) {
        if (manual && statusPill) statusPill.textContent = `v${installed}`;
        if (manual) showToast('Could not reach GitHub right now');
        return;
      }

      const data = await resp.json();
      const tagName = String(data?.tag_name || '').trim();
      const version = tagName.replace(/^v/i, '');
      const assets = Array.isArray(data?.assets) ? data.assets : [];
      const extAsset = assets.find(a => /chrome-extension.*\.zip$/i.test(String(a?.name || '')))
        || assets.find(a => /\.zip$/i.test(String(a?.name || '')) && !/companion/i.test(String(a?.name || '')));
      const release = version ? {
        tagName,
        version,
        htmlUrl: data?.html_url || RELEASES_LATEST_URL,
        zipUrl: extAsset?.browser_download_url || null,
      } : null;

      await chrome.storage.local.set({
        extLastUpdateCheckMs: Date.now(),
        extCachedLatestRelease: release,
      }).catch(() => {});

      if (!release) {
        if (manual) showToast(`MediaSniff extension v${installed} is up to date`);
        return;
      }

      if (manual || release.tagName !== stored.extDismissedReleaseTag) {
        renderBanner(release, manual);
      } else if (statusPill && isRemoteNewer(release.version, installed)) {
        statusPill.textContent = `New: v${release.version}`;
      }
    } catch (_) {
      if (manual) showToast('Update check failed — open GitHub Releases manually');
    } finally {
      if (checkBtn) {
        checkBtn.disabled = false;
        checkBtn.textContent = 'Check';
      }
    }
  }

  async function dismiss() {
    const banner = document.getElementById('extUpdateBanner');
    banner?.classList.add('hidden');
    if (currentLatest?.tagName) {
      await chrome.storage.local.set({ extDismissedReleaseTag: currentLatest.tagName }).catch(() => {});
    }
  }

  function init() {
    if (initialized) return;
    initialized = true;
    const installed = getInstalledVersion();
    const statusPill = document.getElementById('extUpdateStatusPill');
    const footerVer = document.getElementById('footerVersionTag');
    if (statusPill) statusPill.textContent = `v${installed}`;
    if (footerVer) footerVer.textContent = `· v${installed}`;

    document.getElementById('extCheckUpdateBtn')?.addEventListener('click', () => {
      check(true);
    });
    document.getElementById('extDismissUpdateBtn')?.addEventListener('click', () => {
      dismiss();
    });
    document.getElementById('extDownloadUpdateBtn')?.addEventListener('click', () => {
      const target = currentLatest?.zipUrl || currentLatest?.htmlUrl || RELEASES_LATEST_URL;
      if (currentLatest?.zipUrl && chrome.downloads?.download) {
        chrome.downloads.download({ url: currentLatest.zipUrl, filename: 'mediasniff-chrome-extension.zip' }, () => {
          if (chrome.runtime?.lastError) {
            chrome.tabs?.create?.({ url: currentLatest?.htmlUrl || RELEASES_LATEST_URL });
          } else {
            showToast('Downloading mediasniff-chrome-extension.zip...');
          }
        });
      } else {
        chrome.tabs?.create?.({ url: target });
      }
    });

    setTimeout(() => { check(false); }, 900);
  }

  return { init, check, dismiss };
})();