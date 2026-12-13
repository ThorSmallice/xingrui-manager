/* 星瑞管家 · 线性图标集（24×24，stroke 风格，与 Flyme Auto 去色图标语言一致） */
const ICONS = {
  home: '<path d="M4 10.5 12 4l8 6.5V20a1 1 0 0 1-1 1h-4.5v-6h-5v6H5a1 1 0 0 1-1-1z"/>',
  folder: '<path d="M3.5 7.5A2 2 0 0 1 5.5 5.5h3.2a2 2 0 0 1 1.5.7l.9 1.1a2 2 0 0 0 1.5.7h5.4a2 2 0 0 1 2 2v6.5a2 2 0 0 1-2 2H5.5a2 2 0 0 1-2-2z"/>',
  file: '<path d="M13.5 3.5H7a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V9z"/><path d="M13.5 3.5V9H19"/>',
  apk: '<rect x="4" y="3.5" width="16" height="17" rx="3.5"/><path d="M8.5 12.2 11 14.6l4.6-4.4"/>',
  android: '<path d="M6.5 9.5h11a1 1 0 0 1 1 1v6.5a2.5 2.5 0 0 1-2.5 2.5h-8A2.5 2.5 0 0 1 5.5 17v-6.5a1 1 0 0 1 1-1z"/><path d="M8 9.5 6.7 6.6M16 9.5l1.3-2.9"/><circle cx="9.5" cy="14" r=".8" fill="currentColor" stroke="none"/><circle cx="14.5" cy="14" r=".8" fill="currentColor" stroke="none"/>',
  install: '<path d="M12 4v9.5"/><path d="m8.2 10.2 3.8 3.8 3.8-3.8"/><path d="M5 16.5v1.5a2.5 2.5 0 0 0 2.5 2.5h9a2.5 2.5 0 0 0 2.5-2.5v-1.5"/>',
  wifi: '<path d="M3.6 9.2a13 13 0 0 1 16.8 0"/><path d="M6.7 12.5a8.5 8.5 0 0 1 10.6 0"/><path d="M9.7 15.7a4 4 0 0 1 4.6 0"/><circle cx="12" cy="19" r="1.1" fill="currentColor" stroke="none"/>',
  hotspot: '<circle cx="12" cy="12" r="2.4"/><path d="M8.6 8.6a4.8 4.8 0 0 0 0 6.8M15.4 15.4a4.8 4.8 0 0 0 0-6.8"/><path d="M5.9 5.9a8.6 8.6 0 0 0 0 12.2M18.1 18.1a8.6 8.6 0 0 0 0-12.2"/>',
  share: '<circle cx="17.5" cy="6" r="2.5"/><circle cx="6.5" cy="12" r="2.5"/><circle cx="17.5" cy="18" r="2.5"/><path d="m8.7 10.8 6.6-3.6M8.7 13.2l6.6 3.6"/>',
  phone: '<rect x="6.5" y="2.5" width="11" height="19" rx="3"/><path d="M10.5 18.5h3"/>',
  qr: '<rect x="3.5" y="3.5" width="6.5" height="6.5" rx="1.5"/><rect x="14" y="3.5" width="6.5" height="6.5" rx="1.5"/><rect x="3.5" y="14" width="6.5" height="6.5" rx="1.5"/><path d="M14 14h2.5v2.5H14zM18 14h2.5v2.5H18zM14 18h2.5v2.5H14zM18 18h2.5v2.5H18z"/>',
  link: '<path d="M10 13.5a4 4 0 0 0 5.7 0l2.6-2.6a4 4 0 0 0-5.7-5.7L11.5 6.4"/><path d="M14 10.5a4 4 0 0 0-5.7 0l-2.6 2.6a4 4 0 0 0 5.7 5.7l1.1-1.1"/>',
  left: '<path d="M14.5 5.5 8 12l6.5 6.5"/>',
  right: '<path d="M9.5 5.5 16 12l-6.5 6.5"/>',
  chevron: '<path d="M9.5 6 15 12l-5.5 6"/>',
  search: '<circle cx="11" cy="11" r="6.5"/><path d="m16 16 4 4"/>',
  storage: '<ellipse cx="12" cy="6.5" rx="7" ry="3"/><path d="M5 6.5v11c0 1.7 3.1 3 7 3s7-1.3 7-3v-11"/><path d="M5 12c0 1.7 3.1 3 7 3s7-1.3 7-3"/>',
  apps: '<rect x="3.5" y="3.5" width="7" height="7" rx="2"/><rect x="13.5" y="3.5" width="7" height="7" rx="2"/><rect x="3.5" y="13.5" width="7" height="7" rx="2"/><rect x="13.5" y="13.5" width="7" height="7" rx="2"/>',
  settings: '<circle cx="12" cy="12" r="3"/><path d="M19.4 14.5a1.7 1.7 0 0 0 .3 1.9l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.9-.3 1.7 1.7 0 0 0-1 1.5v.2a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.9.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.9 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.9l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.9.3H10a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.9-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.9V10a1.7 1.7 0 0 0 1.5 1h.2a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"/>',
  clock: '<circle cx="12" cy="12" r="8.5"/><path d="M12 7.5V12l3 2"/>',
  battery: '<rect x="2.5" y="8" width="16" height="8" rx="2.5"/><path d="M21 11v2"/><rect x="4.5" y="10" width="10" height="4" rx="1" fill="currentColor" stroke="none"/>',
  signal: '<path d="M4 20v-4M9.3 20V12M14.6 20V8M20 20V4"/>',
  sun: '<circle cx="12" cy="12" r="4"/><path d="M12 2.5v2M12 19.5v2M4.2 4.2l1.4 1.4M18.4 18.4l1.4 1.4M2.5 12h2M19.5 12h2M4.2 19.8l1.4-1.4M18.4 5.6l1.4-1.4"/>',
  moon: '<path d="M20 14.5A8.5 8.5 0 0 1 9.5 4a8.5 8.5 0 1 0 10.5 10.5z"/>',
  refresh: '<path d="M20 11a8 8 0 1 0-.8 4.5"/><path d="M20 4.5V11h-6.5"/>',
  check: '<path d="m5 12.5 4.5 4.5L19 7.5"/>',
  close: '<path d="m6.5 6.5 11 11M17.5 6.5l-11 11"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  upload: '<path d="M12 20V9"/><path d="m7.8 12.8 4.2-4 4.2 4"/><path d="M4.5 6.5V5A1.5 1.5 0 0 1 6 3.5h12a1.5 1.5 0 0 1 1.5 1.5v1.5"/>',
  download: '<path d="M12 4v11"/><path d="m7.8 11 4.2 4 4.2-4"/><path d="M4.5 17.5V19A1.5 1.5 0 0 0 6 20.5h12a1.5 1.5 0 0 0 1.5-1.5v-1.5"/>',
  shield: '<path d="M12 3.5 5 6.2v5.3c0 4.2 2.9 7.6 7 9 4.1-1.4 7-4.8 7-9V6.2z"/><path d="m9 12 2.2 2.2L15.5 10"/>',
  info: '<circle cx="12" cy="12" r="8.5"/><path d="M12 11v5.5"/><circle cx="12" cy="8" r=".9" fill="currentColor" stroke="none"/>',
  lock: '<rect x="4.5" y="10" width="15" height="10.5" rx="3"/><path d="M8 10V7.5a4 4 0 0 1 8 0V10"/>',
  trash: '<path d="M4.5 7h15"/><path d="M9.5 7V5.5a1.5 1.5 0 0 1 1.5-1.5h2a1.5 1.5 0 0 1 1.5 1.5V7"/><path d="M6.5 7l.8 12a2 2 0 0 0 2 1.9h5.4a2 2 0 0 0 2-1.9l.8-12"/>',
  more: '<circle cx="6" cy="12" r="1.2" fill="currentColor" stroke="none"/><circle cx="12" cy="12" r="1.2" fill="currentColor" stroke="none"/><circle cx="18" cy="12" r="1.2" fill="currentColor" stroke="none"/>',
  grid: '<rect x="4" y="4" width="6.5" height="6.5" rx="2"/><rect x="13.5" y="4" width="6.5" height="6.5" rx="2"/><rect x="4" y="13.5" width="6.5" height="6.5" rx="2"/><rect x="13.5" y="13.5" width="6.5" height="6.5" rx="2"/>',
  list: '<path d="M4 6.5h16M4 12h16M4 17.5h16"/>',
  car: '<path d="M4.5 15.5 6 9.5a2.5 2.5 0 0 1 2.4-1.9h7.2A2.5 2.5 0 0 1 18 9.5l1.5 6"/><path d="M3.5 15.5h17v2.6a1.4 1.4 0 0 1-1.4 1.4h-1.2a1.4 1.4 0 0 1-1.4-1.4v-.6H7.5v.6a1.4 1.4 0 0 1-1.4 1.4H4.9a1.4 1.4 0 0 1-1.4-1.4z"/><path d="M7 12.5h10"/>',
  temp: '<path d="M10 13.6V6a2 2 0 1 1 4 0v7.6a4 4 0 1 1-4 0z"/><path d="M12 10.5v5"/>',
  brightness: '<circle cx="12" cy="12" r="4"/><path d="M12 3v1.8M12 19.2V21M5 12H3.2M20.8 12H19M6.8 6.8 5.5 5.5M18.5 18.5l-1.3-1.3M6.8 17.2l-1.3 1.3M18.5 5.5l-1.3 1.3"/>',
  volume: '<path d="M4 9.5h3l4-3.5v12l-4-3.5H4z"/><path d="M14.5 9a4.5 4.5 0 0 1 0 6"/>',
  transfer: '<path d="M4 8.5h13"/><path d="m14 5 3.5 3.5L14 12"/><path d="M20 15.5H7"/><path d="m10 12 -3.5 3.5L10 19"/>',
  users: '<circle cx="9" cy="8.5" r="3.5"/><path d="M2.8 20a6.2 6.2 0 0 1 12.4 0"/><path d="M16 5.2a3.5 3.5 0 0 1 0 6.6"/><path d="M18 20a6.2 6.2 0 0 0-2-4.6"/>',
  speed: '<path d="M4 17.5a9 9 0 1 1 16 0"/><path d="m12 12 4-3.5"/><circle cx="12" cy="12" r="1.4" fill="currentColor" stroke="none"/>',
  hdd: '<rect x="3" y="6" width="18" height="12" rx="3"/><path d="M3 13h18"/><circle cx="16.5" cy="16" r="1" fill="currentColor" stroke="none"/>',
  sd: '<path d="M7 3.5h7l4 4V20a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 20V5a1.5 1.5 0 0 1 1-1.5z"/><path d="M10 7v3M13 7v3"/>',
  usb: '<path d="M12 21V8"/><circle cx="12" cy="6" r="2"/><path d="m8.5 13.5 3.5-3 3.5 3"/><rect x="7" y="13.5" width="3" height="3" rx=".8"/><circle cx="16.5" cy="15" r="1.6"/>',
  power: '<path d="M12 3.5v8"/><path d="M7.2 6.4a7.5 7.5 0 1 0 9.6 0"/>',
  signal_off: '<path d="M4 20v-4M9.3 20V12M14.6 20V8M20 20V4"/><path d="m3.5 3.5 17 17" stroke-width="1.8"/>',
  wifi_off: '<path d="M3.6 9.2a13 13 0 0 1 5.3-2.6"/><path d="M6.7 12.5a8.5 8.5 0 0 1 4.2-1.9"/><path d="M9.7 15.7a4 4 0 0 1 3.3-.2"/><circle cx="12" cy="19" r="1.1" fill="currentColor" stroke="none"/><path d="m3.5 3.5 17 17"/>',
  eye: '<path d="M2.8 12S6 5.5 12 5.5 21.2 12 21.2 12 18 18.5 12 18.5 2.8 12 2.8 12z"/><circle cx="12" cy="12" r="3"/>',
  edit: '<path d="M15.5 4.5 19.5 8.5 8 20H4v-4z"/><path d="m13.5 6.5 4 4"/>',
  copy: '<rect x="8.5" y="8.5" width="11" height="11" rx="2.5"/><path d="M15.5 8.5V6a1.5 1.5 0 0 0-1.5-1.5H6A1.5 1.5 0 0 0 4.5 6v8A1.5 1.5 0 0 0 6 15.5h2.5"/>',
  back: '<path d="M10 6.5 4.5 12l5.5 5.5"/><path d="M4.5 12H20"/>',
  sort: '<path d="M4 7h12M4 12h8M4 17h4"/>',
  filter: '<path d="M4 5.5h16l-6.2 7.3v5.4l-3.6 1.8v-7.2z"/>',
  play: '<path d="M7.5 5.2 18.5 12l-11 6.8z"/>',
  pause: '<path d="M8.5 5.5v13M15.5 5.5v13"/>',
  external: '<path d="M14 4.5h5.5V10"/><path d="M19.5 4.5 11 13"/><path d="M18 14v4.5a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 4 18.5v-11A1.5 1.5 0 0 1 5.5 6H10"/>',
  reboot: '<path d="M20 12a8 8 0 1 1-3.2-6.4"/><path d="M20 4.5V11h-6.2"/>',
  dot: '<circle cx="12" cy="12" r="4" fill="currentColor" stroke="none"/>'
};

function icon(name, cls) {
  const body = ICONS[name] || ICONS.dot;
  return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" ' +
    'stroke-linecap="round" stroke-linejoin="round"' + (cls ? ' class="' + cls + '"' : '') + '>' + body + '</svg>';
}

document.addEventListener('DOMContentLoaded', function () {
  document.querySelectorAll('[data-i]').forEach(function (el) {
    el.innerHTML = icon(el.getAttribute('data-i'));
    el.removeAttribute('data-i');
  });
});
