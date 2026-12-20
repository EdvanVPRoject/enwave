import type { AppSettings, PairInfo, PlaylistSummary, TrackItem } from '../types.ts';
import { icons } from '../ui/icons.ts';

function escHtml(raw: string | null | undefined): string {
  return String(raw ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

export interface AudioQualityOptionItem {
  id: string;
  label: string;
  desc: string;
}

export function renderPlaylistPickerModalHtml(input: {
  pickerTrack: TrackItem;
  playlists: PlaylistSummary[];
}): string {
  return `
    <div class="modal-backdrop">
      <div class="modal-card">
        <div class="modal-head">
          <div class="modal-title">Tambah ke Playlist</div>
          <button class="icon-btn" data-action="close-modal">${icons.close(18)}</button>
        </div>
        <div style="font-size:12.5px;color:var(--text-secondary);">${escHtml(input.pickerTrack.title)} — ${escHtml(input.pickerTrack.artist)}</div>
        <form id="create-playlist-form" style="display:flex;gap:8px;">
          <input class="text-input" name="plName" placeholder="Buat playlist baru & langsung tambah..." style="flex:1;" />
          <button type="submit" class="primary-btn">Buat</button>
        </form>
        <div style="display:flex;flex-direction:column;gap:4px;max-height:240px;overflow-y:auto;">
          ${
            input.playlists.length === 0
              ? `<div class="empty-state" style="padding:14px;">Belum ada playlist. Ketik nama di atas untuk membuat.</div>`
              : input.playlists
                  .map(
                    (pl) => `
                  <button class="pl-item-btn" data-action="add-to-playlist" data-id="${escHtml(pl.id)}" style="border:1px solid var(--border);">
                    <span class="pl-item-title">${escHtml(pl.name)}</span>
                    <span class="pl-item-count">${pl.trackCount} lagu</span>
                  </button>
                `,
                  )
                  .join('')
          }
        </div>
      </div>
    </div>
  `;
}

export function renderPairModalHtml(input: {
  pairInfo: PairInfo | null;
  serverOrigin: string;
}): string {
  return `
    <div class="modal-backdrop">
      <div class="modal-card">
        <div class="modal-head">
          <div class="modal-title">Sinkron Desktop ↔ HP Android</div>
          <button class="icon-btn" data-action="close-modal">${icons.close(18)}</button>
        </div>
        ${
          input.pairInfo
            ? `
              <div class="qr-box">${input.pairInfo.qrSvg}</div>
              <div style="text-align:center;font-family:var(--font-mono);font-size:12.5px;color:var(--text);">${escHtml(input.pairInfo.connectUrl)}</div>
            `
            : `<div class="empty-state" style="padding:14px;">Memuat QR pairing...</div>`
        }
        <form id="pair-connect-form" style="display:flex;flex-direction:column;gap:10px;">
          <label class="field-label">
            URL Server Sinkronisasi (contoh: http://10.123.8.136:8787 atau http://127.0.0.1:8787 via USB ADB)
            <input class="text-input" name="pairUrl" value="${escHtml(input.serverOrigin)}" />
          </label>
          <button type="submit" class="primary-btn">Hubungkan Server</button>
        </form>
      </div>
    </div>
  `;
}

export function renderSettingsModalHtml(input: {
  settings: AppSettings;
  serverOrigin: string;
  qualityOptions: readonly AudioQualityOptionItem[];
  tempCacheCount: number;
}): string {
  const curQ =
    input.settings.preferredQuality === 'high' ||
    input.settings.preferredQuality === 'standard'
      ? input.settings.preferredQuality
      : 'max';
  return `
    <div class="modal-backdrop">
      <div class="modal-card">
        <div class="modal-head">
          <div class="modal-title">Pengaturan ENWave</div>
          <button class="icon-btn" data-action="close-modal">${icons.close(18)}</button>
        </div>
        <form id="settings-form" style="display:flex;flex-direction:column;gap:12px;">
          <label class="field-label">
            Nama Perangkat Ini
            <input class="text-input" name="deviceName" value="${escHtml(input.settings.deviceName)}" />
          </label>
          <label class="field-label">
            Kualitas Audio Default
            <select class="text-input" name="preferredQuality">
              ${input.qualityOptions
                .map(
                  (opt) =>
                    `<option value="${opt.id}" ${curQ === opt.id ? 'selected' : ''}>${escHtml(opt.label)} — ${escHtml(opt.desc)}</option>`,
                )
                .join('')}
            </select>
          </label>
          <label class="field-label">
            YouTube Data API v3 Key (Resmi)
            <input class="text-input" type="password" name="youtubeApiKey" value="${escHtml(input.settings.youtubeApiKey)}" placeholder="AIza..." />
          </label>
          <label class="field-label">
            Server Sinkronisasi URL
            <input class="text-input" name="serverUrl" value="${escHtml(input.serverOrigin)}" />
          </label>
          <div style="font-size:11.5px;color:var(--text-muted);line-height:1.5;">
            Shortcut Desktop: <code>Space</code> Play/Pause · <code>Ctrl+K</code> Cari · <code>←/→</code> Seek ±5s · <code>Shift+N/P</code> Next/Prev · <code>L</code> Lirik · <code>F</code> Fokus · <code>M</code> Mute.
          </div>
          <div style="border-top:1px solid var(--border);padding-top:10px;display:flex;flex-direction:column;gap:8px;">
            <div style="font-size:12px;font-weight:700;color:var(--text-primary);">Pustaka &amp; Cache Sementara</div>
            <div style="display:flex;gap:8px;flex-wrap:wrap;">
              <button type="button" class="secondary-btn" data-action="export-library-json">Ekspor JSON v1</button>
              <button type="button" class="secondary-btn" data-action="import-library-json">Impor JSON v1</button>
              <button type="button" class="secondary-btn" data-action="clear-temp-cache">Bersihkan Cache (${input.tempCacheCount})</button>
            </div>
            <div style="font-size:11px;color:var(--text-muted);">
              Ekspor tidak menyertakan API key, token, atau path lokal. Bersihkan cache tidak menghapus unduhan offline.
            </div>
          </div>
          <button type="submit" class="primary-btn">Simpan Pengaturan</button>
        </form>
      </div>
    </div>
  `;
}
