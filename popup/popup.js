/**
 * MediaSniff — Popup Controller
 * Handles UI rendering, downloads, muxing, and user interactions.
 */

const MEDIA_SNIFF_BUILD = 'YT-AUDIO-FIX-2026-09-14-01';
console.log('[MediaSniff Popup] Build:', MEDIA_SNIFF_BUILD);

// ─── State ──────────────────────────────────────────────────────────
let currentTabId = null;
let mediaItems = [];
let activeDownloads = new Map();
let pageTitle = '';
let pageUrl = '';
let pageThumbnail = null;

let currentMinSize = 0;
let currentQualityPref = 'highest';

// ─── DOM References ─────────────────────────────────────────────────
const mediaListEl = document.getElementById('mediaList');
const emptyStateEl = document.getElementById('emptyState');
const headerSubtitle = document.getElementById('headerSubtitle');
const settingsBtn = document.getElementById('settingsBtn');
const settingsPanel = document.getElementById('settingsPanel');
const clearBtn = document.getElementById('clearBtn');
const scanBtn = document.getElementById('scanBtn'); // new
const toastEl = document.getElementById('toast');

// ─── Icons ──────────────────────────────────────────────────────────
const ICONS = {
  video: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="23,7 16,12 23,17"/><rect x="1" y="5" width="15" height="14" rx="2" ry="2"/></svg>`,
  audio: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 18V5l12-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="18" cy="16" r="3"/></svg>`,
  audioSmall: `<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 18V5l12-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="18" cy="16" r="3"/></svg>`,
  subtitle: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="2" y="4" width="20" height="16" rx="2"/><path d="M7 15h4M13 15h4M7 11h10"/></svg>`,
  download: `<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"><path d="M21 15v4a2 2 0 01-2 2H5a2 2 0 01-2-2v-4"/><polyline points="7,10 12,15 17,10"/><line x1="12" y1="15" x2="12" y2="3"/></svg>`,
  copy: `<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 01-2-2V4a2 2 0 012-2h9a2 2 0 012 2v1"/></svg>`,
  mux: `<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M8 3v3a2 2 0 01-2 2H3m18 0h-3a2 2 0 01-2-2V3m0 18v-3a2 2 0 012-2h3M3 16h3a2 2 0 012 2v3"/></svg>`,
  rename: `<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 20h9"/><path d="M16.5 3.5a2.121 2.121 0 0 1 3 3L7 19l-4 1 1-4L16.5 3.5z"/></svg>`
};

// ─── Init ───────────────────────────────────────────────────────────
document.addEventListener('DOMContentLoaded', async () => {
  let [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
  if (!tab) {
    const tabs = await chrome.tabs.query({ active: true, lastFocusedWindow: true });
    tab = tabs[0];
  }
  if (tab) {
    currentTabId = tab.id;
    pageTitle = tab.title || '';
    pageUrl = tab.url || '';
  }

  // Load settings
  const settings = await chrome.storage.local.get({ minSizeFilter: '0', qualityPref: 'highest' });
  currentMinSize = parseInt(settings.minSizeFilter, 10);
  currentQualityPref = settings.qualityPref;
  
  const minSizeSelect = document.getElementById('minSizeFilter');
  const qualitySelect = document.getElementById('qualityPref');
  if (minSizeSelect) minSizeSelect.value = settings.minSizeFilter;
  if (qualitySelect) qualitySelect.value = settings.qualityPref;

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

  // Listen for real-time updates from background immediately with debounce
  let mediaUpdateTimer = null;
  chrome.runtime.onMessage.addListener((msg) => {
    if (msg.type === 'MEDIA_UPDATED' && (!currentTabId || msg.tabId === currentTabId)) {
      if (mediaUpdateTimer) clearTimeout(mediaUpdateTimer);
      mediaUpdateTimer = setTimeout(() => {
        loadMedia();
      }, 300);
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
    settingsPanel.classList.toggle('open');
  });

  // Advanced features toggle handling
  const advancedToggle = document.getElementById('advancedToggle');

  // Initialize toggle state based on stored preference and permissions
  chrome.storage.local.get({ advancedEnabled: false }, async (data) => {
    const hasPerm = await chrome.permissions.contains({ permissions: ['nativeMessaging', 'tabs'] });
    if (hasPerm) {
      if (!data.advancedEnabled) {
        chrome.storage.local.set({ advancedEnabled: true });
      }
      advancedToggle.checked = true;
    } else {
      if (data.advancedEnabled) {
        chrome.storage.local.set({ advancedEnabled: false });
      }
      advancedToggle.checked = false;
    }
    updateAdvancedUIState();
  });

  // Handle toggle changes
  advancedToggle.addEventListener('change', async () => {
    if (advancedToggle.checked) {
      const granted = await chrome.permissions.request({
        permissions: ['nativeMessaging', 'tabs']
      });
      if (granted) {
        chrome.storage.local.set({ advancedEnabled: true });
      } else {
        advancedToggle.checked = false;
        chrome.storage.local.set({ advancedEnabled: false });
      }
    } else {
      await chrome.permissions.remove({ permissions: ['nativeMessaging', 'tabs'] });
      chrome.storage.local.set({ advancedEnabled: false });
    }
    updateAdvancedUIState();
  });

  // Update UI based on permissions and native host availability
  async function updateAdvancedUIState() {
    const permGranted = await chrome.permissions.contains({ permissions: ['nativeMessaging', 'tabs'] });
    let nativeHostAvailable = false;
    if (permGranted) {
      try {
        // Query native app status through the service worker (the sole native messaging owner)
        const resp = await chrome.runtime.sendMessage({ type: 'NATIVE_PING' });
        nativeHostAvailable = resp?.available === true;
      } catch (e) {
        nativeHostAvailable = false;
      }
    }
    console.log('Advanced features:', { permGranted, nativeHostAvailable });
  }

  clearBtn?.addEventListener('click', async () => {
    if (currentTabId) {
      await chrome.runtime.sendMessage({ type: 'CLEAR_MEDIA', tabId: currentTabId });
      mediaItems = [];
      renderMediaList();
      showToast('Cleared all detected media');
    }
  });

  scanBtn?.addEventListener('click', () => {
    if (currentTabId) {
      chrome.tabs.sendMessage(currentTabId, { type: 'SCAN_MEDIA_NOW' }).catch(() => {});
      showToast('Scanning for media...');
      setTimeout(loadMedia, 500);
    }
  });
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

  // Audio rendition selector (compact side-by-side multi-select chips)
  if (item.audioRenditions && item.audioRenditions.length > 0) {
    const defaultAudioIdx = Math.max(0, item.audioRenditions.findIndex(a => a.isDefault));
    html += `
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

  // Subtitle download options — compact side-by-side grid + bulk check/uncheck
  if (item.subtitles && item.subtitles.length > 0) {
    html += `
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

  // Mux section — shown when both video variants and audio renditions exist
  if (item.variants && item.variants.length > 0 && item.audioRenditions && item.audioRenditions.length > 0) {
    const defRend = item.audioRenditions.find(a => a.isDefault) || item.audioRenditions[0];
    html += `
    <div class="mux-section">
      <div class="mux-title">${ICONS.mux} Multiplexer</div>
      <div class="mux-description">Combine video + audio tracks into a single file in-browser.</div>
      <div class="mux-tracks">
        <div class="mux-track"><div class="mux-track-dot video"></div>Video: <strong>${escHtml(item.variants[0].label)}</strong></div>
        <div class="mux-track"><div class="mux-track-dot audio"></div>Audio: <strong id="mux-audio-label-${item.id}">${escHtml(defRend?.name || defRend?.language || 'Default')}</strong></div>
      </div>
    </div>`;
  }

  // Action buttons
  html += `
    <div class="card-actions">
      <button class="btn btn-download" id="dl-${item.id}" title="Download">
        ${ICONS.download} Download
      </button>
      ${(item.variants?.length > 0 && item.audioRenditions?.length > 0) || (item.source === 'youtube') ? `
        <button class="btn btn-mux" id="mux-${item.id}" title="Download & combine video+audio">
          ${ICONS.mux} Mux
        </button>
      ` : ''}
      ${item.type !== 'subtitle' && item.type !== 'audio' ? `
        <button class="btn btn-secondary" id="audioBtn-${item.id}" title="Download audio only (.m4a)">
          ${ICONS.audioSmall} Audio
        </button>
      ` : ''}
      <button class="btn btn-secondary" id="streamToDisk-${item.id}" title="Stream to disk using File System API (Saves Memory)">
        Stream to Disk
      </button>
      <button class="btn btn-secondary" id="ytdlp-${item.id}" title="Download via yt-dlp native app">
        <span style="font-family:var(--font-mono);font-size:10px;font-weight:600;">yt-dlp</span>
      </button>
      <button class="btn btn-secondary" id="copy-${item.id}" title="Copy URL">
        ${ICONS.copy}
      </button>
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

  // If HLS/DASH stream has separate audio renditions, we MUST mux it to get audio!
  if (item.audioRenditions && item.audioRenditions.length > 0 && item.audioRenditions.some(a => a.url || a.uri)) {
    const qualitySelect = document.getElementById(`quality-${item.id}`);
    const qualityIndex = qualitySelect ? parseInt(qualitySelect.value) : 0;
    const variant = item.variants?.[qualityIndex];
    const height = variant?.height;
    if (item.directMp4Urls && height && item.directMp4Urls[height]) {
      const filename = getSmartName(item);
      chrome.runtime.sendMessage({ type: 'DOWNLOAD_DIRECT', url: item.directMp4Urls[height], filename });
      showToast('Downloading direct MP4...');
      return;
    }
    await handleMuxDownload(item);
    return;
  }

  // Instagram reels & videos — download highest quality (mux DASH if DASH is max resolution, or direct progressive)
  if (item.source === 'instagram') {
    const qualitySelect = document.getElementById(`quality-${item.id}`);
    const qualityIndex = qualitySelect ? parseInt(qualitySelect.value) : 0;
    const selectedVariant = item.variants?.[qualityIndex] || item.variants?.[0];
    const filename = getSmartName(item);

    if (selectedVariant && selectedVariant.isDash && item.audioRenditions && item.audioRenditions.length > 0) {
      showToast('Downloading & muxing 1080p Instagram Reel...');
      setCardDownloadStarting(item.id, 'Muxing 1080p Reel...');
      chrome.runtime.sendMessage({
        type: 'START_DOWNLOAD',
        itemId: item.id,
        item,
        downloadType: 'mux',
        options: { filename, qualityIndex, audioIndex: 0 }
      });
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
      audioTrackId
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