import type { PlayHistoryEntry, TrackItem } from '../types.ts';
import { icons } from '../ui/icons.ts';
import {
  formatRelativeTime,
  planDesktopHomeSections,
} from '../utils/syncLogic.ts';

export const DESKTOP_ONBOARDING_ARTISTS_LIST = [
  'Hindia',
  'Tulus',
  'Bernadya',
  'Fourtwnty',
  'Nadin Amizah',
  'Kunto Aji',
  'The Weeknd',
  'SZA',
];

function escHtml(raw: string | null | undefined): string {
  return String(raw ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

export interface HomeViewRenderInput {
  greeting: string;
  activeTrack: TrackItem | null;
  activePositionMs: number;
  isPlaying: boolean;
  activeDurationMs: number;
  history: PlayHistoryEntry[];
  favorites: TrackItem[];
  offlineTracks: TrackItem[];
  catalogPool: TrackItem[];
  forYouCandidates: TrackItem[];
  discoverCandidates: TrackItem[];
  onboardingArtists: string[];
  onboardingDraft: ReadonlySet<string>;
  onboardingDismissed: boolean;
  onboardingExpanded: boolean;
  connected: boolean;
  radioStations: TrackItem[];
  renderArt: (url: string | null | undefined, fallbackIcon: string) => string;
  renderTrackRow: (track: TrackItem) => string;
}

/**
 * B6 Modularized Home View renderer extracted cleanly from main.ts while keeping
 * exact DOM data-action attributes for the single delegated event listener.
 */
export function renderHomeViewHtml(input: HomeViewRenderInput): string {
  const isOfflineNoCatalog = !input.connected && input.catalogPool.length === 0;
  const plan = planDesktopHomeSections({
    activeTrack: input.activeTrack,
    activePositionMs: input.activePositionMs,
    activeDurationMs: input.activeDurationMs,
    history: input.history,
    favorites: input.favorites,
    offlineTracks: input.offlineTracks,
    catalogPool: input.catalogPool,
    forYouCandidates: input.forYouCandidates,
    discoverCandidates: input.discoverCandidates,
    onboardingArtists: input.onboardingArtists,
    isOfflineNoCatalog,
  });

  const isReturningUser = input.history.length > 0 || input.favorites.length > 0;
  const showInitialOnboarding =
    !isReturningUser && !input.onboardingDismissed && input.onboardingArtists.length === 0;
  const showOnboarding = input.onboardingExpanded || showInitialOnboarding;
  const primary = plan.primaryAction;
  const showPause = input.activeTrack && input.isPlaying;

  const collections = [
    {
      slug: 'viral-id',
      title: 'Viral Indonesia',
      sub: 'Lagu populer & viral di Indonesia',
      cover: '/covers/spotify-2026.jpg',
    },
    {
      slug: 'viral-global',
      title: 'Viral Global',
      sub: 'Hits internasional teratas',
      cover: '/covers/flac-jazz.jpg',
    },
    {
      slug: 'viral-social',
      title: 'Trending TikTok & YouTube',
      sub: 'Ramai di internet saat ini',
      cover: '/covers/dj-tiktok.jpg',
    },
    {
      slug: 'indie-id',
      title: 'Indie Indonesia',
      sub: 'Fourtwnty · Hindia · Fiersa Besari',
      cover: '/covers/indie-id.jpg',
    },
  ];

  const renderTrackCards = (tracks: TrackItem[]) => `
      <div class="card-grid recommendation-grid">
        ${tracks
          .map(
            (t) => `
          <button class="media-card" data-action="play-track" data-id="${escHtml(t.id)}">
            <div class="card-cover">
              ${input.renderArt(t.artworkUrl, icons.music(28))}
              <span class="card-play-fab">${icons.play(16)}</span>
            </div>
            <div class="card-title" title="${escHtml(t.title)}">${escHtml(t.title)}</div>
            <div class="card-meta" title="${escHtml(t.artist)}">${escHtml(t.artist)}</div>
          </button>
        `,
          )
          .join('')}
      </div>
    `;

  const onboardingBlock = showOnboarding
    ? `<section class="onboarding-card">
          <div style="display:flex;align-items:center;justify-content:space-between;gap:8px;">
            <div>
              <div style="font-size:14px;font-weight:700;">Pilih artis favorit (opsional)</div>
              <div style="font-size:12px;color:var(--text-secondary);margin-top:2px;">Bisa dilewati atau diubah kapan saja.</div>
            </div>
          </div>
          <div class="chip-row" style="margin-bottom:0;">
            ${DESKTOP_ONBOARDING_ARTISTS_LIST.map(
              (artist) =>
                `<button class="chip ${input.onboardingDraft.has(artist) ? 'active' : ''}" data-action="toggle-onboarding-artist" data-val="${escHtml(artist)}">${escHtml(artist)}</button>`,
            ).join('')}
          </div>
          <div style="display:flex;gap:8px;flex-wrap:wrap;">
            <button class="primary-btn" data-action="save-onboarding" ${input.onboardingDraft.size === 0 ? 'disabled' : ''}>Simpan</button>
            <button class="secondary-btn" data-action="skip-onboarding">${input.onboardingExpanded ? 'Tutup' : 'Lewati'}</button>
          </div>
        </section>`
    : '';

  const trendingSection = `
      <section class="section-block">
        <div class="section-head">
          <h2 class="section-title">Trending</h2>
        </div>
        <div class="card-grid">
          ${collections
            .map(
              (c) => `
            <button class="media-card" data-action="open-catalog" data-val="${escHtml(c.slug)}">
              <div class="card-cover">
                <img src="${c.cover}" alt="${escHtml(c.title)}" loading="lazy" />
                <span class="card-play-fab">${icons.play(16)}</span>
              </div>
              <div class="card-title">${escHtml(c.title)}</div>
              <div class="card-meta">${escHtml(c.sub)}</div>
            </button>
          `,
            )
            .join('')}
        </div>
      </section>
    `;

  return `
      <div class="page-header">
        <div>
          <h1 class="page-title">${escHtml(input.greeting)}</h1>
        </div>
        <button class="secondary-btn" data-action="toggle-onboarding-panel" title="Atur artis pilihanmu">${icons.sliders(14)} Atur selera</button>
      </div>

      <section class="home-hero-card">
        <div style="display:flex;align-items:center;gap:14px;min-width:0;flex:1;">
          ${
            primary.artworkUrl
              ? `<div class="home-hero-art">${input.renderArt(primary.artworkUrl, icons.music(22))}</div>`
              : ''
          }
          <div style="min-width:0;flex:1;">
            <div class="home-hero-title" title="${escHtml(primary.title)}">${escHtml(primary.title)}</div>
            <div class="home-hero-sub" ${input.activeTrack ? 'data-home-time' : ''} title="${escHtml(primary.subtitle)}">${escHtml(primary.subtitle)}</div>
            ${
              primary.progressFraction !== null
                ? `<div class="hero-progress" aria-label="Progres pemutaran"><div class="hero-progress-fill" style="width:${Math.round(primary.progressFraction * 100)}%;"></div></div>`
                : ''
            }
          </div>
        </div>
        <button class="primary-btn" data-action="play-home-primary">${showPause ? icons.pause(15) : icons.play(15)} ${showPause ? 'Jeda' : escHtml(primary.buttonLabel)}</button>
      </section>

      ${input.onboardingExpanded ? onboardingBlock : ''}

      ${
        plan.recentlyPlayed.length > 0
          ? `<section class="section-block">
              <div class="section-head">
                <h2 class="section-title">Baru diputar</h2>
                <button class="text-link-btn" data-action="nav" data-val="recent">Lihat semua</button>
              </div>
              <div class="card-grid">
                ${plan.recentlyPlayed
                  .map(
                    (entry) => `
                  <button class="media-card" data-action="play-track" data-id="${escHtml(entry.track.id)}">
                    <div class="card-cover">
                      ${input.renderArt(entry.track.artworkUrl, icons.music(28))}
                      <span class="card-play-fab">${icons.play(16)}</span>
                    </div>
                    <div class="card-title" title="${escHtml(entry.track.title)}">${escHtml(entry.track.title)}</div>
                    <div class="card-meta" title="${escHtml(entry.track.artist)}">${escHtml(entry.track.artist)} · ${escHtml(formatRelativeTime(entry.lastPlayedAt))}</div>
                  </button>
                `,
                  )
                  .join('')}
              </div>
            </section>`
          : ''
      }

      ${
        plan.forYou.length > 0
          ? `<section class="section-block">
              <div class="section-head">
                <h2 class="section-title">Dibuat untuk kamu</h2>
              </div>
              ${renderTrackCards(plan.forYou)}
            </section>`
          : ''
      }

      ${
        plan.artistSpotlightTitle && plan.artistSpotlightTracks.length > 0
          ? `<section class="section-block">
              <div class="section-head">
                <h2 class="section-title">${escHtml(plan.artistSpotlightTitle)}</h2>
              </div>
              ${renderTrackCards(plan.artistSpotlightTracks)}
            </section>`
          : ''
      }

      ${
        plan.discover.length > 0
          ? `<section class="section-block">
              <div class="section-head">
                <h2 class="section-title">Temukan artis baru</h2>
              </div>
              ${renderTrackCards(plan.discover)}
            </section>`
          : ''
      }

      ${
        plan.forgottenFavorites.length > 0
          ? `<section class="section-block">
              <div class="section-head">
                <h2 class="section-title">Favorit lama</h2>
              </div>
              ${renderTrackCards(plan.forgottenFavorites)}
            </section>`
          : ''
      }

      ${trendingSection}

      ${!input.onboardingExpanded && showInitialOnboarding ? onboardingBlock : ''}

      ${
        input.radioStations.length > 0
          ? `<section class="section-block">
              <div class="section-head">
                <h2 class="section-title">Radio Live</h2>
              </div>
              <div class="track-list">
                ${input.radioStations.slice(0, 4).map((st) => input.renderTrackRow(st)).join('')}
              </div>
            </section>`
          : ''
      }
    `;
}
