function svg(path: string, size = 18, strokeWidth = 1.85, fill = 'none'): string {
  return `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="${fill}" stroke="currentColor" stroke-width="${strokeWidth}" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${path}</svg>`;
}

export const icons = {
  home: (s = 19) => svg('<path d="M3 10.5L12 3l9 7.5"/><path d="M5 9.5V20a1 1 0 0 0 1 1h4.5v-6h3v6H18a1 1 0 0 0 1-1V9.5"/>', s),
  search: (s = 19) => svg('<circle cx="11" cy="11" r="7.5"/><path d="m20 20-3.8-3.8"/>', s),
  library: (s = 19) => svg('<path d="M4 5v14"/><path d="M9 5v14"/><path d="M14 5l6 14"/>', s),
  clock: (s = 19) => svg('<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3.5 2"/>', s),
  download: (s = 17) => svg('<path d="M12 3v12"/><path d="m7 10 5 5 5-5"/><path d="M4 20h16"/>', s),
  check: (s = 17) => svg('<path d="M20 6 9 17l-5-5"/>', s),
  play: (s = 18) => `<svg width="${s}" height="${s}" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M6.5 4.8a1 1 0 0 1 1.5-.86l11.2 6.7a1 1 0 0 1 0 1.72L8 19.06a1 1 0 0 1-1.5-.86V4.8z"/></svg>`,
  pause: (s = 18) => `<svg width="${s}" height="${s}" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><rect x="6" y="4.5" width="4.2" height="15" rx="1.2"/><rect x="13.8" y="4.5" width="4.2" height="15" rx="1.2"/></svg>`,
  prev: (s = 18) => `<svg width="${s}" height="${s}" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><rect x="4" y="5" width="2.4" height="14" rx="1"/><path d="M19 5.5v13L8.2 12 19 5.5z"/></svg>`,
  next: (s = 18) => `<svg width="${s}" height="${s}" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><rect x="17.6" y="5" width="2.4" height="14" rx="1"/><path d="M5 5.5v13L15.8 12 5 5.5z"/></svg>`,
  shuffle: (s = 16) => svg('<path d="M16 3h5v5"/><path d="M4 20 21 3"/><path d="M21 16v5h-5"/><path d="M15 15l6 6"/><path d="M4 4l5 5"/>', s),
  repeat: (s = 16) => svg('<path d="m17 2 4 4-4 4"/><path d="M3 11v-1a4 4 0 0 1 4-4h14"/><path d="m7 22-4-4 4-4"/><path d="M21 13v1a4 4 0 0 1-4 4H3"/>', s),
  repeatOne: (s = 16) => svg('<path d="m17 2 4 4-4 4"/><path d="M3 11v-1a4 4 0 0 1 4-4h14"/><path d="m7 22-4-4 4-4"/><path d="M21 13v1a4 4 0 0 1-4 4H3"/><path d="M11 10h1v4"/>', s),
  heart: (s = 17, filled = false) =>
    filled
      ? `<svg width="${s}" height="${s}" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z"/></svg>`
      : svg('<path d="M19.5 12.57 12 20l-7.5-7.43A5 5 0 0 1 12 5.64a5 5 0 0 1 7.5 6.93z"/>', s),
  plus: (s = 17) => svg('<path d="M12 5v14"/><path d="M5 12h14"/>', s),
  listPlus: (s = 17) => svg('<path d="M3 6h12"/><path d="M3 12h12"/><path d="M3 18h8"/><path d="M18 14v6"/><path d="M15 17h6"/>', s),
  queue: (s = 17) => svg('<path d="M3 6h18"/><path d="M3 12h12"/><path d="M3 18h12"/><path d="m19 14 3 2-3 2v-4z"/>', s),
  trash: (s = 16) => svg('<path d="M3 6h18"/><path d="M8 6V4h8v2"/><path d="M6 6l1 14h10l1-14"/>', s),
  volume: (s = 18) => svg('<path d="M11 5 6 9H2v6h4l5 4V5z"/><path d="M15.5 8.5a5 5 0 0 1 0 7"/><path d="M18.5 5.5a9 9 0 0 1 0 13"/>', s),
  volumeMute: (s = 18) => svg('<path d="M11 5 6 9H2v6h4l5 4V5z"/><path d="m22 9-6 6"/><path d="m16 9 6 6"/>', s),
  lyrics: (s = 17) => svg('<path d="M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3z"/><path d="M19 10v2a7 7 0 0 1-14 0v-2"/><path d="M12 19v3"/><path d="M8 22h8"/>', s),
  sliders: (s = 17) => svg('<path d="M4 21v-7"/><path d="M4 10V3"/><path d="M12 21v-9"/><path d="M12 8V3"/><path d="M20 21v-5"/><path d="M20 12V3"/><path d="M2 14h4"/><path d="M10 8h4"/><path d="M18 16h4"/>', s),
  timer: (s = 17) => svg('<path d="M10 2h4"/><path d="M12 14 15 11"/><circle cx="12" cy="14" r="8"/>', s),
  laptop: (s = 16) => svg('<rect x="3" y="4" width="18" height="12" rx="2"/><path d="M2 20h20"/>', s),
  phone: (s = 16) => svg('<rect x="6" y="2" width="12" height="20" rx="2.5"/><path d="M11 18h2"/>', s),
  qr: (s = 17) => svg('<rect x="3" y="3" width="7" height="7"/><rect x="14" y="3" width="7" height="7"/><rect x="3" y="14" width="7" height="7"/><path d="M14 14h3v3h-3z"/><path d="M20 14v7h-7"/>', s),
  settings: (s = 17) => svg('<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.08a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.08a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"/>', s),
  chevronDown: (s = 20) => svg('<path d="m6 9 6 6 6-6"/>', s),
  close: (s = 18) => svg('<path d="M18 6 6 18"/><path d="m6 6 12 12"/>', s),
  music: (s = 18) => svg('<path d="M9 18V5l12-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="18" cy="16" r="3"/>', s),
  radio: (s = 18) => svg('<circle cx="12" cy="12" r="2"/><path d="M16.2 7.8a6 6 0 0 1 0 8.4"/><path d="M7.8 16.2a6 6 0 0 1 0-8.4"/><path d="M19.1 4.9a10 10 0 0 1 0 14.2"/><path d="M4.9 19.1a10 10 0 0 1 0-14.2"/>', s),
  expand: (s = 16) => svg('<path d="M15 3h6v6"/><path d="M9 21H3v-6"/><path d="m21 3-7 7"/><path d="m3 21 7-7"/>', s),
  back: (s = 18) => svg('<path d="m15 18-6-6 6-6"/>', s),
  more: (s = 18) => `<svg width="${s}" height="${s}" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><circle cx="5" cy="12" r="1.8"/><circle cx="12" cy="12" r="1.8"/><circle cx="19" cy="12" r="1.8"/></svg>`,
  disc: (s = 18) => svg('<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="2.5"/>', s),
  flame: (s = 18) => svg('<path d="M12 2c.5 4.2-3 6.2-3 10a5 5 0 0 0 10 0c0-3.2-2.2-5.2-3.5-7-.3 1.7-1.4 2.5-2.5 2.5 0-2-.2-3.8-1-5.5z"/>', s),
  enwaveLogo: (s = 28) => `<svg width="${s}" height="${s}" viewBox="0 0 32 32" fill="none" aria-hidden="true"><rect x="0.75" y="0.75" width="30.5" height="30.5" rx="8.25" fill="#111114" stroke="#2E2E36" stroke-width="1.5"/><path d="M5.5 18.5C8 18.5 8.5 10.5 11.5 10.5C14.5 10.5 14 21.5 17 21.5C20 21.5 20.5 12 23 12C25 12 25.5 16.5 26.8 16.5" stroke="#FFFFFF" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round"/></svg>`,
  panelRight: (s = 17) => svg('<rect x="3" y="4" width="18" height="16" rx="2"/><path d="M15 4v16"/>', s),
  refresh: (s = 14) => svg('<path d="M21 12a9 9 0 1 1-2.64-6.36"/><path d="M21 3v6h-6"/>', s),
  ban: (s = 17) => svg('<circle cx="12" cy="12" r="9"/><path d="m4.93 4.93 14.14 14.14"/>', s),
};
