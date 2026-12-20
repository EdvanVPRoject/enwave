import { formatRecallActiveDuration, type RecallSummary, type RecallWindow } from '../utils/recallLogic.ts';

function esc(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

/**
 * Modular pure-black monochrome Recall view (B4 + B6 modularization of main.ts).
 */
export function renderRecallViewHtml(
  summary: RecallSummary | null,
  activeWindow: RecallWindow,
  loading: boolean,
): string {
  const ranges: { id: RecallWindow; wire: string; label: string }[] = [
    { id: 'days7', wire: '7d', label: '7 Hari' },
    { id: 'days30', wire: '30d', label: '30 Hari' },
    { id: 'month', wire: 'month', label: 'Bulan Ini' },
  ];

  const sinceText = summary?.verifiedSinceEpochMs
    ? `Data lokal terverifikasi sejak ${new Date(summary.verifiedSinceEpochMs).toLocaleDateString('id-ID', {
        day: 'numeric',
        month: 'short',
        year: 'numeric',
      })}`
    : 'Statistik sesi dengar lokal pada perangkat ini';

  if (loading && !summary) {
    return `
      <h1 class="page-title">EnWave Recall</h1>
      <div class="page-subtitle">${esc(sinceText)}</div>
      <div class="empty-state" style="margin-top:16px;">Memuat ringkasan Recall lokal…</div>
    `;
  }

  const s: RecallSummary = summary ?? {
    window: activeWindow,
    recordingEnabled: true,
    totalActiveMs: 0,
    totalValidPlays: 0,
    totalReplays: 0,
    topArtists: [],
    mostReplayedTracks: [],
    knownGenres: [],
    hourlyActiveMs: Array.from({ length: 24 }, () => 0),
    monthOverMonthDeltaPct: null,
    previousMonthActiveMs: 0,
    verifiedSinceEpochMs: null,
    hasLegacyAggregateOnlyHistory: false,
  };

  const maxHour = Math.max(1, ...s.hourlyActiveMs);
  const deltaText =
    s.monthOverMonthDeltaPct !== null
      ? `${s.monthOverMonthDeltaPct >= 0 ? '+' : ''}${s.monthOverMonthDeltaPct.toFixed(1)}% vs bulan lalu`
      : '';

  return `
    <div class="section-head" style="margin-bottom:6px;flex-wrap:wrap;gap:10px;">
      <div>
        <h1 class="page-title" style="margin:0;">EnWave Recall</h1>
        <div class="page-subtitle">${esc(sinceText)}</div>
      </div>
      <div class="mode-switcher-pill">
        ${ranges
          .map(
            (r) =>
              `<button class="mode-pill-btn ${activeWindow === r.id ? 'active' : ''}" data-action="recall-range" data-val="${r.wire}">${r.label}</button>`,
          )
          .join('')}
      </div>
    </div>

    ${
      s.hasLegacyAggregateOnlyHistory
        ? `<div class="onboarding-card" style="margin-top:12px;">
            <div style="font-size:12px;color:var(--text-secondary);">Riwayat lama hanya mencatat jumlah putar tanpa distribusi jam atau genre, sehingga tidak ditampilkan sebagai statistik rinci.</div>
          </div>`
        : ''
    }

    <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:12px;margin:16px 0;">
      <div class="now-card">
        <div class="card-meta">Waktu Aktif</div>
        <div style="font-size:24px;font-weight:800;color:var(--text);">${esc(formatRecallActiveDuration(s.totalActiveMs))}</div>
        ${deltaText ? `<div class="card-meta">${esc(deltaText)}</div>` : ''}
      </div>
      <div class="now-card">
        <div class="card-meta">Pemutaran Valid</div>
        <div style="font-size:24px;font-weight:800;color:var(--text);">${s.totalValidPlays}</div>
        <div class="card-meta">${s.totalReplays} putar ulang</div>
      </div>
    </div>

    ${
      s.totalActiveMs === 0 && s.totalValidPlays === 0
        ? `<div class="empty-state">Belum ada sesi dengar terverifikasi pada rentang ini.</div>`
        : `
          <div class="now-card" style="margin-bottom:14px;">
            <div style="font-size:13px;font-weight:700;color:var(--text);">Pola Jam Dengar (Waktu Lokal 00–23)</div>
            <div style="display:flex;align-items:flex-end;gap:4px;height:78px;padding-top:8px;">
              ${s.hourlyActiveMs
                .map((ms, h) => {
                  const pct = ms > 0 ? Math.max(12, Math.round((ms / maxHour) * 100)) : 6;
                  return `<div title="Jam ${String(h).padStart(2, '0')}:00 · ${esc(formatRecallActiveDuration(ms))}" style="flex:1;height:${pct}%;border-radius:3px 3px 0 0;background:${ms > 0 ? '#fafafa' : '#1f1f24'};"></div>`;
                })
                .join('')}
            </div>
            <div style="display:flex;justify-content:space-between;font-family:var(--font-mono);font-size:10.5px;color:var(--text-muted);">
              <span>00</span><span>06</span><span>12</span><span>18</span><span>23</span>
            </div>
          </div>

          <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:12px;margin-bottom:14px;">
            ${
              s.topArtists.length > 0
                ? `<div class="now-card">
                    <div style="font-size:13px;font-weight:700;color:var(--text);margin-bottom:4px;">Artis Teratas</div>
                    ${s.topArtists
                      .map(
                        (a, i) => `
                        <div style="display:flex;justify-content:space-between;gap:8px;font-size:12.5px;padding:3px 0;">
                          <span style="color:var(--text);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">${i + 1}. ${esc(a.artist)}</span>
                          <span style="color:var(--text-secondary);font-family:var(--font-mono);flex-shrink:0;">${a.validPlays}x · ${esc(formatRecallActiveDuration(a.activeMs))}</span>
                        </div>`,
                      )
                      .join('')}
                  </div>`
                : ''
            }
            ${
              s.mostReplayedTracks.length > 0
                ? `<div class="now-card">
                    <div style="font-size:13px;font-weight:700;color:var(--text);margin-bottom:4px;">Lagu Paling Sering Diputar Ulang</div>
                    ${s.mostReplayedTracks
                      .map(
                        (tr) => `
                        <div style="display:flex;justify-content:space-between;gap:8px;font-size:12.5px;padding:3px 0;">
                          <span style="color:var(--text);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">${esc(tr.title)} · <span style="color:var(--text-secondary);">${esc(tr.artist)}</span></span>
                          <span style="color:var(--text);font-family:var(--font-mono);font-weight:700;flex-shrink:0;">${tr.replays}x</span>
                        </div>`,
                      )
                      .join('')}
                  </div>`
                : ''
            }
          </div>

          ${
            s.knownGenres.length > 0
              ? `<div class="now-card" style="margin-bottom:14px;">
                  <div style="font-size:13px;font-weight:700;color:var(--text);margin-bottom:4px;">Genre yang Diketahui</div>
                  ${(() => {
                    const maxG = Math.max(1, ...s.knownGenres.map((g) => g.activeMs));
                    return s.knownGenres
                      .map((g) => {
                        const pct = Math.max(8, Math.round((g.activeMs / maxG) * 100));
                        return `
                          <div style="margin:4px 0;">
                            <div style="display:flex;justify-content:space-between;font-size:12px;">
                              <span style="color:var(--text);">${esc(g.genre)}</span>
                              <span style="color:var(--text-secondary);font-family:var(--font-mono);">${esc(formatRecallActiveDuration(g.activeMs))}</span>
                            </div>
                            <div class="hero-progress" style="max-width:100%;margin-top:4px;"><div class="hero-progress-fill" style="width:${pct}%;"></div></div>
                          </div>
                        `;
                      })
                      .join('');
                  })()}
                </div>`
              : ''
          }
        `
    }

    <div class="now-card" style="margin-top:14px;gap:10px;">
      <div style="font-size:13px;font-weight:700;color:var(--text);">Privasi & Kontrol Recall</div>
      <button class="toggle-row" data-action="toggle-recall-recording">
        <span style="text-align:left;">Catat statistik Recall baru<br /><span style="font-size:11px;color:var(--text-muted);">Menonaktifkan pencatatan menghentikan statistik baru dan mengurangi adaptasi personalisasi rekomendasi.</span></span>
        <span class="badge ${s.recordingEnabled ? 'ok' : ''}">${s.recordingEnabled ? 'ON' : 'OFF'}</span>
      </button>
      <div style="display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;">
        <span style="font-size:11.5px;color:var(--text-secondary);">Hapus statistik sesi Recall saja. Favorit, playlist, dan unduhan offline tidak dihapus.</span>
        <button class="secondary-btn" data-action="clear-recall-data" style="color:var(--danger);">Hapus Data Recall</button>
      </div>
    </div>
  `;
}
