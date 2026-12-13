/* 星瑞管家 · 公共外框（状态栏 + SmartBar），各页面通过 data-* 注入差异 */

const NAV = [
  { id: 'home',    label: '首页',   icon: 'home' },
  { id: 'files',   label: '文件',   icon: 'folder' },
  { id: 'apk',     label: '应用',   icon: 'apk' },
  { id: 'hotspot', label: '传输',   icon: 'hotspot' },
  { id: 'settings',label: '设置',   icon: 'settings' }
];

function topbar(pageName, opts) {
  opts = opts || {};
  return `
  <header class="topbar">
    <div class="brand">
      <div class="mark">${icon('car')}</div>
      <div class="brand-name">星瑞管家</div>
      <div class="brand-div"></div>
      <div class="page-name">${pageName}</div>
    </div>
    <div class="sb-right">
      <div class="sb-ico">${icon('signal')}<span class="num">4G</span></div>
      <div class="sb-ico">${icon('wifi')}<span>XingRui-5G</span></div>
      <div class="sb-ico">${icon('battery')}<span class="num">82%</span></div>
      <div class="sb-sep"></div>
      <div class="sb-weather">${icon('sun')}<span>24°C 晴</span></div>
      <div class="sb-time">14:26</div>
    </div>
  </header>`;
}

function smartbar(activeId, info) {
  info = info || {};
  const dock = NAV.map(n =>
    `<div class="dock-item ${n.id === activeId ? 'active' : ''}">${icon(n.icon)}<span>${n.label}</span></div>`
  ).join('');

  return `
  <footer class="smartbar">
    <div class="smart-info">
      <div class="ico-box ${info.tone || 'blue'}">${icon(info.icon || 'storage')}</div>
      <div class="col">
        <div class="t-sm" style="color:var(--text-3);font-size:.6875rem">${info.label || '本机存储'}</div>
        <div class="t-sm" style="color:var(--text-1);font-weight:500">${info.value || '已用 38.4 GB / 64 GB'}</div>
      </div>
      <div class="bar thin" style="width:7rem;margin-left:.75rem"><i style="width:${info.pct || 60}%"></i></div>
    </div>

    <nav class="dock">
      ${dock}
      <div class="dock-sep"></div>
      <div class="dock-item">${icon('apps')}<span>全部应用</span></div>
    </nav>

    <div class="quick">
      <div class="btn icon">${icon('brightness')}</div>
      <div class="btn icon">${icon('volume')}</div>
      <div class="btn icon" id="theme-btn">${icon('moon')}</div>
    </div>
  </footer>`;
}

function mountChrome() {
  const body = document.body;
  const page = body.dataset.page || '';
  const title = body.dataset.title || '';

  const top = document.getElementById('topbar');
  if (top) top.outerHTML = topbar(title, {});

  const bar = document.getElementById('smartbar');
  if (bar) {
    const info = {
      icon: body.dataset.infoIcon || 'storage',
      tone: body.dataset.infoTone || 'blue',
      label: body.dataset.infoLabel || '本机存储',
      value: body.dataset.infoValue || '已用 38.4 GB / 64 GB',
      pct: body.dataset.infoPct || 60
    };
    bar.outerHTML = smartbar(page, info);
  }

  const tb = document.getElementById('theme-btn');
  if (tb) tb.addEventListener('click', () => document.body.classList.toggle('theme-light'));
}

document.addEventListener('DOMContentLoaded', () => {
  document.querySelectorAll('[data-i]').forEach(el => {
    el.innerHTML = icon(el.getAttribute('data-i'));
    el.removeAttribute('data-i');
  });
  mountChrome();
  // 二次补渲染 SmartBar 中的 data-i
  document.querySelectorAll('[data-i]').forEach(el => {
    el.innerHTML = icon(el.getAttribute('data-i'));
    el.removeAttribute('data-i');
  });
});
