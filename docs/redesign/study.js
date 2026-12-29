const $ = (id) => document.getElementById(id);
const paths = {
  grid: 'M3 3h7v9H3zM14 3h7v5h-7zM14 12h7v9h-7zM3 16h7v5H3z',
  moon: 'M20.8 14.5A9 9 0 0 1 9.5 3.2a9 9 0 1 0 11.3 11.3Z',
  sun: 'M17 12a5 5 0 1 1-10 0 5 5 0 1 1 10 0M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5',
  layers: 'M2 8l10-5 10 5-10 5zM2 12l10 5 10-5M2 16l10 5 10-5',
  reset: 'M3 4v6h6M3 10a9 9 0 1 1 1 7',
  search: 'M17 10.5a6.8 6.8 0 1 1-13.6 0 6.8 6.8 0 1 1 13.6 0Zm-1.4 4.9L21 21',
  right: 'M9 5l7 7-7 7',
  down: 'M6 9l6 6 6-6',
  back: 'M19 12H4m7-7-7 7 7 7',
  plus: 'M12 4v16M4 12h16',
  close: 'M6 6l12 12M18 6 6 18',
  check: 'M4 12l5 5L20 6',
  home: 'M3 10l9-7 9 7v9q0 2-2 2h-5v-7h-4v7H5q-2 0-2-2Z',
  image:
    'M6 3h12q3 0 3 3v12q0 3-3 3H6q-3 0-3-3V6q0-3 3-3M3 17l5-5 4 4 4-6 5 6M9.5 8a1.5 1.5 0 1 0-3 0 1.5 1.5 0 1 0 3 0',
  apps: 'M4 5h2m5 0h2m5 0h2M4 12h2m5 0h2m5 0h2M4 19h2m5 0h2m5 0h2',
  bolt: 'M14 2 4 14h7l-1 8 10-12h-7z',
  spark: 'M10 4C9 11 8 12 2 13c6 1 7 2 8 9 1-7 2-8 8-9-6-1-7-2-8-9ZM18 2v6m-3-3h6',
  news: 'M3 4h14v15a2 2 0 0 0 4 0V8h-4m2 13H6q-3 0-3-3ZM7 9h6m-6 4h6m-6 4h4',
  shield: 'M12 2 4 5v7q0 6 8 10 8-4 8-10V5ZM9 12l2 2 4-5',
  cloud: 'M7 19a5 5 0 0 1-.5-10 6 6 0 0 1 11.8 1 4.5 4.5 0 0 1 0 9ZM12 16V9m-3 3 3-3 3 3',
  info: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0ZM12 11v6m0-10v.5',
  history: 'M3 5v5h5m-5 0a9 9 0 1 1 1 7m8-10v5l3 2',
  more: 'M5 12h.1m6.9 0h.1m6.9 0h.1',
  mic: 'M9 6a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0Zm-4 5a7 7 0 0 0 14 0m-7 7v4',
  up: 'M12 20V4m-7 7 7-7 7 7',
  insert: 'M19 19 5 5M5 15V5h10',
  bookmark: 'M5 5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2v16l-7-4-7 4Z',
  send: 'M3 4l18 8-18 8 3-8zM6 12h15',
  calendar: 'M5 5h14q2 0 2 2v12q0 2-2 2H5q-2 0-2-2V7q0-2 2-2ZM3 10h18M8 3v4m8-4v4m-7 8h6m-3-3v6',
  remove: 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0ZM8 12h8',
  small: 'M8 5h9v9H8Z',
  medium: 'M3 5h18v9H3ZM12 5v9',
  big: 'M4 3h16v16H4ZM12 3v16M4 11h16',
  auto: 'M5 18v-4m7 4V5m7 13V9',
  lock: 'M5 10h14v11H5ZM8 10V7a4 4 0 0 1 8 0v3',
  copy: 'M9 9h12v12H9ZM5 16H3V3h13v2',
  delete: 'M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15m-9 4v7m4-7v7',
  split: 'M3 4h18v16H3ZM12 4v16',
  bell: 'M4 17c3-3 2-6 2-8a6 6 0 0 1 12 0c0 2-1 5 2 8ZM10 20q2 3 4 0',
  file: 'M5 3h9l5 5v13H5ZM14 3v6h5',
  stop: 'M6 6h12v12H6Z',
};
function icon(name, n = 21) {
  return `<svg aria-hidden="true" width="${n}" height="${n}" viewBox="0 0 24 24" fill="${name === 'stop' ? 'currentColor' : 'none'}" stroke="currentColor" stroke-width="${['more', 'apps'].includes(name) ? 3.5 : 1.8}" stroke-linecap="round" stroke-linejoin="round"><path d="${paths[name]}"/></svg>`;
}
const status = `<div class="status" aria-hidden="true"><span>11:38</span><svg width="56" height="15" fill="currentColor" viewBox="0 0 56 15"><path d="M1 13 14 2v11ZM17 5Q25-1 33 5l-8 9Z"/><rect x="37" y="3" width="16" height="10" rx="2" fill="none" stroke="currentColor"/><rect x="38.5" y="4.5" width="12" height="7" rx="1"/><path d="M55 6v4" stroke="currentColor"/></svg></div>`;
document
  .querySelectorAll('[data-icon]')
  .forEach((el) => (el.innerHTML = icon(el.dataset.icon, el.className === 'mark' ? 21 : 17)));
const [prefs, ai, home] = document.querySelectorAll('.content');
home.oncontextmenu = (e) => {
  e.preventDefault();
  if (!mode) menu(e.target.closest('.tile') ? 'tile' : 'empty');
};
for (const el of [prefs, ai]) el.insertAdjacentHTML('afterend', status);

const scale = new ResizeObserver((entries) =>
  entries.forEach(({ target, contentRect }) => target.style.setProperty('--zoom', contentRect.width / 402)),
);
document.querySelectorAll('.frame').forEach((el) => scale.observe(el));
const esc = (s) =>
  String(s)
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
    .replaceAll(String.fromCharCode(8212), '-');
const circle = (id, name, label, cls = '') =>
  `<button class="circle ${cls}" data-a="${id}" aria-label="${label}" title="${label}">${icon(name)}</button>`;
const arrow = `<span class="next">${icon('right', 15)}</span>`;
function row(id, label, name, tail = '', cls = '') {
  return `<button class="row ${cls}" data-a="${id}">${name ? icon(name) : ''}<span class="grow">${label}</span>${tail}</button>`;
}
function toast(el, message, undo) {
  el.parentElement.querySelector('.toast')?.remove();
  const t = document.createElement('div');
  t.className = 'toast hstack';
  t.innerHTML = `<span role="status" class="grow">${esc(message)}</span>${undo ? '<button class="accent">Undo</button>' : ''}`;
  el.after(t);
  if (undo)
    t.querySelector('button').onclick = () => {
      t.remove();
      undo();
    };
  setTimeout(() => t.remove(), 4200);
}
function closeSheet(el) {
  el.parentElement.querySelector('.overlay')?.remove();
  el.inert = false;
  el.opener?.focus({ preventScroll: true });
}
function sheet(el, title, html) {
  if (!el.inert) el.opener = document.activeElement;
  el.parentElement.querySelector('.overlay')?.remove();
  el.inert = true;
  const o = document.createElement('div');
  o.className = 'cover overlay';
  o.innerHTML = `<div role="dialog" aria-label="${esc(title)}" class="sheet glass scroll"><div class="subhead hstack"><span class="grow">${esc(title)}</span>${circle('dismiss', 'close', 'Close')}</div>${html}</div>`;
  el.after(o);
  o.onclick = (e) => {
    if (e.target === o) closeSheet(el);
  };
  o.querySelector('button').focus({ preventScroll: true });
}
const groups = [
  [
    'Launcher',
    [
      [
        'Home screen',
        'home',
        '#2675ed',
        'By use',
        ['Layout', 'Lock layout', 'Shortcuts on big tiles', 'Greeting'],
      ],
      [
        'Wallpaper & icons',
        'image',
        '#7751d8',
        '',
        ['Wallpaper studio', 'Wallpaper colours', 'Themed icons', 'Icons and names', 'Reduce transparency'],
      ],
      ['App drawer', 'apps', '#159c96', 'Shelves', ['Drawer style', 'Hidden apps', 'Work hours']],
      ['Search bar', 'search', '#64758f', '', ['Tap action', 'Position', 'Voice search']],
      ['Quick action', 'bolt', '#ee8b21', 'Ask AI', ['Quick action tile', 'More shortcuts']],
    ],
  ],
  [
    'Intelligence & feeds',
    [
      [
        'Ask AI',
        'spark',
        '#605bea',
        '',
        ['AI services', 'Default model', 'Save chats', 'AI papers and news', 'Usage and cost'],
      ],
      ['At a glance', 'sun', '#269fd8', '', ['City for weather', 'Air quality', 'Base currency', 'Currencies']],
      ['News', 'news', '#e94660', '', ['Google Discover', 'Topics']],
    ],
  ],
  [
    'System',
    [
      [
        'Permissions',
        'shield',
        '#3680ea',
        '',
        ['Microphone', 'Notification access', 'Usage access', 'Location', 'Contacts', 'Accessibility'],
      ],
      ['Sync & backup', 'cloud', '#219360', '', ['Sync with Google Drive', 'Backup', 'Restore']],
      ['About', 'info', '#66758d', '4.1', ['AI Launcher 4.1']],
    ],
  ],
];
const cats = groups.flatMap((g) => g[1]);
const flags = {
  'Lock layout': false,
  'Shortcuts on big tiles': true,
  'Themed icons': true,
  'Wallpaper colours': false,
  'Reduce transparency': false,
  'Voice search': true,
  'AI papers and news': false,
  'Save chats': true,
  'Google Discover': false,
};
const options = {
  Layout: ['By use', 'My own'],
  'Drawer style': ['Shelves', 'A to Z'],
  'Tap action': ['App search', 'Google', 'Ask AI'],
  'Quick action tile': ['Ask AI', 'Torch', 'Timer'],
  Position: ['Above dock', 'Top', 'Hidden'],
};
const values = Object.fromEntries(Object.entries(options).map(([k, v]) => [k, v[0]]));
let category = -1,
  query = '',
  scroll = 0;
function indexRows() {
  const term = query.trim().toLowerCase();
  const filter = groups
    .map(([title, list]) => {
      let buttons = '';
      for (const item of list) {
        const [name, g, color, summary, items] = item;
        const value =
          {
            'Home screen': values.Layout,
            'App drawer': values['Drawer style'],
            'Quick action': values['Quick action tile'],
            'Ask AI': chosen.length + ' model' + (chosen.length === 1 ? '' : 's'),
          }[name] || summary;
        const badge = `<span class="badge" style="--color:${color}">${icon(g, 19)}</span>`;
        const hits =
          !term || name.toLowerCase().includes(term)
            ? [name]
            : items.filter((s) => s.toLowerCase().includes(term));
        buttons += hits
          .map((hit) =>
            row(
              'cat' + cats.indexOf(item),
              badge + '<span>' + hit + '</span>',
              '',
              `<span class="detail">${hit === name ? value : name}</span>${arrow}`,
            ).replace('class="grow"', 'class="grow hstack" style="gap:13px"'),
          )
          .join('');
      }
      return buttons ? `<h3>${title}</h3><div class="group">${buttons}</div>` : '';
    })
    .join('');
  $('results').innerHTML = filter || '<p class="note">No matching settings. Try “icons” or “weather”.</p>';
}
function settings() {
  if (category < 0) {
    prefs.innerHTML = `<div class="page scroll"><h1>Settings</h1><label class="search hstack">${icon('search')}<input aria-label="Search settings" type="search" placeholder="Search settings" value="${esc(query)}"></label><div id="results"></div></div>`;
    prefs.querySelector('input').oninput = (e) => {
      query = e.target.value;
      indexRows();
    };
    indexRows();
    prefs.firstChild.scrollTop = scroll;
  } else {
    const [title, , , , items] = cats[category];
    const rows = items
      .map((key) =>
        key in flags
          ? `<button class="row" data-a="flag${key}" role="switch" aria-checked="${flags[key]}"><span class="grow">${key}</span><span class="toggle"></span></button>`
          : row('setting' + key, key, '', `<span class="detail">${values[key] || ''}</span>${arrow}`),
      )
      .join('');
    prefs.innerHTML = `<div class="page scroll"><div class="subhead hstack">${circle('back', 'back', 'Back to settings')}${title}</div><div class="group">${rows}</div><div class="note">${category === 0 ? 'Lock layout prevents moving, resizing and removing tiles. Try it in the Calendar preview.' : ''}</div></div>`;
  }
}
function settingAction(id) {
  if (id === 'back') {
    category = -1;
    settings();
  } else if (id.startsWith('cat')) {
    scroll = prefs.firstChild.scrollTop;
    category = Number(id.slice(3));
    settings();
  } else if (id.startsWith('flag')) {
    let key = id.slice(4);
    flags[key] = !flags[key];
    if (key === 'Reduce transparency') solid();
    if (key === 'Lock layout') menu('tile');
    const b = prefs.querySelector('[role=switch][data-a="' + id + '"]');
    b.setAttribute('aria-checked', flags[key]);
  } else if (id.startsWith('setting')) {
    const key = id.slice(7);
    if (options[key])
      sheet(
        prefs,
        key,
        options[key]
          .map((s, i) => row('option' + key + '|' + i, s, '', s === values[key] ? icon('check') : ''))
          .join(''),
      );
    else if (key === 'Default model') pickModels(prefs);
    else toast(prefs, key + ' · preview only');
  } else if (id.startsWith('option')) {
    const [key, i] = id.slice(6).split('|');
    values[key] = options[key][i];
    closeSheet(prefs);
    settings();
    if (key === 'Layout') {
      if (size === 3 && values.Layout !== 'By use') size = 2;
      menu('tile');
    }
  }
}

const prism = `<svg class="prism" aria-hidden="true" width="82" height="82" viewBox="0 0 90 90">
<defs>
 <linearGradient id="a" x2=".85" y2=".7"><stop stop-color="#fff"/><stop offset=".36" stop-color="#87ecff"/><stop offset=".63" stop-color="#729bff"/><stop offset=".84" stop-color="#ebccff"/><stop offset="1" stop-color="#fff"/></linearGradient>
 <linearGradient id="b" x1=".7" y1="0" x2=".3" y2="1"><stop stop-color="#fff"/><stop offset=".4" stop-color="#e8fdff"/><stop offset=".72" stop-color="#9e8cfa"/><stop offset="1" stop-color="#d5ebff"/></linearGradient>
</defs>
<path fill="url(#a)" stroke="#e0eaff" d="M42 5Q45-2 48 5C54 28 59 36 85 42Q92 45 85 48C59 54 54 62 48 85Q45 92 42 85C36 62 30 54 5 48Q-2 45 5 42C30 36 36 28 42 5Z"/>
<path fill="url(#b)" d="M45 2C39 40 50 41 4 45C41 53 37 63 45 88C49 51 38 50 86 45C54 38 52 30 45 2"/>
<path fill="#ffffffaa" d="M45 21Q44 44 68 45Q44 46 45 69Q44 46 22 45Q44 44 45 21"/>
</svg>`;
const models = ['Gemini Flash', 'GPT-4.1', 'Claude Sonnet'];
let chosen = [0],
  draft = '',
  web = false,
  turns = [],
  busy = false,
  timer,
  historyList = [],
  file = false;
const prompts = ['Plan a weekend in Lisbon', 'Draft a quick reply'];
function pickModels(el) {
  sheet(
    el,
    'Choose models',
    models
      .map((s, i) =>
        row('model' + i, s, 'spark', chosen.includes(i) ? icon('check') : '', chosen.includes(i) ? 'accent' : ''),
      )
      .join('') +
      '<div class="note">Each selected model receives the same question and attachments. This demo stays offline.</div><button class="primary" data-a="dismiss">Done</button>',
  );
}
function drawAI() {
  const wasTyping = document.activeElement === ai.querySelector('textarea') && draft.length > 0;
  const chat = turns.length > 0;
  const wasChat = ai.classList.contains('chat');
  ai.classList.toggle('chat', chat);
  ai.innerHTML = `<div class="wall"></div>
 <div class="toolbar hstack">${circle('history', 'history', 'Chat history', 'glass')}${chat ? '<strong>Ask AI</strong>' : ''}${circle('tools', 'more', 'AI options', 'glass')}</div>
 ${
   chat
     ? `<div class="thread scroll" aria-label="Conversation">${turns.map((t, i) => `<div class="question">${esc(t.q)}</div>${t.answers.map(([model, answer], j) => `<div class="answer"><strong>${model} · Sample</strong>${esc(answer)}${i === turns.length - 1 && busy ? '' : `<div class="hstack">${circle('copy' + i + '|' + j, 'copy', 'Copy answer')}<button data-a="keep${i}|${j}">${icon('home', 18)} Keep on Home</button></div>`}</div>`).join('')}`).join('')}</div>`
     : `<div class="hero">${prism}<h1>Ask AI</h1></div>
 <div class="prompts">${prompts.map((s, i) => row('prompt' + i, s, 'bookmark', icon('insert', 18))).join('')}</div>`
 }
 <div class="composer glass">
 ${file ? row('file', 'Trip notes.txt', 'file', icon('close', 17)) : ''}
 <textarea rows="1" placeholder="${chat ? 'Ask a follow-up' : 'Ask anything…'}" aria-label="Ask AI">${esc(draft)}</textarea>
 <div class="tools hstack">${circle('add', 'plus', 'Add files or web search')}
 <button class="model ${web ? 'web' : ''}" title="${web ? 'Web search on · ' : ''}Choose models" data-a="models">${icon(web ? 'search' : 'spark', 18)}${chosen.length === 1 ? models[chosen[0]] : chosen.length + ' models'}${icon('down', 14)}</button>
 <span class="grow"></span>${circle('mic', 'mic', 'Try dictation')}${circle('send', busy ? 'stop' : 'up', busy ? 'Stop' : 'Send', 'send')}</div></div>`;
  const input = ai.querySelector('textarea');
  input.oninput = () => {
    draft = input.value.replaceAll(String.fromCharCode(8212), '-');
    if (input.value !== draft) input.value = draft;
    input.style.height = 'auto';
    input.style.height = Math.min(input.scrollHeight, 164) + 'px';
    ai.querySelector('.send').disabled = !busy && !draft.trim() && !file;
    ai.classList.toggle('expanded', file || input.offsetHeight > 84);
    if (chat) ai.querySelector('.thread').style.bottom = ai.querySelector('.composer').offsetHeight + 50 + 'px';
  };
  input.onkeydown = (e) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
      e.preventDefault();
      if (!busy) ai.querySelector('.send').click();
    }
  };
  input.oninput();
  if (wasTyping) input.focus({ preventScroll: true });
  if (chat && !wasChat && !matchMedia('(prefers-reduced-motion: reduce)').matches) {
    ai.querySelector('.composer').animate([{ transform: 'translateY(-325px)' }, { transform: 'none' }], {
      duration: 260,
      easing: 'cubic-bezier(.2,0,0,1)',
    });
  }
  if (chat) ai.querySelector('.thread').scrollTop = 1e6;
}
function respond() {
  if (busy) {
    clearInterval(timer);
    busy = false;
    turns.at(-1).answers.forEach((a) => (a[1] += ' (Stopped)'));
    drawAI();
    return;
  }
  if (!draft.trim() && !file) return;
  const q = draft.trim() + (file ? '\nTrip notes.txt' : '');
  const answer = /lisbon|weekend/i.test(q)
    ? [
        'Saturday\nStart in Alfama, walk down to the river and take a sunset ferry.\n\nSunday\nVisit Belém early, then stop for a warm pastel de nata.',
        'Take the first day slowly in Chiado and save Sunday for the gardens and museums of Belém.',
      ]
    : /reply/i.test(q)
      ? [
          'Thanks for checking in! Friday works for me. What time suits you?',
          'Friday sounds great. Shall we meet at noon?',
        ]
      : [
          'This is a local sample response. Try the Lisbon prompt to preview a two-day itinerary.',
          'You can compare replies here and keep one on your home screen.',
        ];
  const turn = { q, answers: chosen.map((i) => [models[i], '']) };
  turns.push(turn);
  draft = '';
  file = false;
  busy = true;
  drawAI();
  let n = 0;
  timer = setInterval(() => {
    n += 4;
    turn.answers.forEach(
      (a, i) => (a[1] = (answer[i] || 'Leave one afternoon open for a walk and a coffee.').slice(0, n)),
    );
    if (n >= Math.max(...answer.map((a) => a.length), chosen.length === 3 ? 52 : 0)) {
      clearInterval(timer);
      busy = false;
      drawAI();
    } else {
      const nodes = ai.querySelectorAll('.answer');
      turn.answers.forEach(
        (a, i) =>
          (nodes[nodes.length - turn.answers.length + i].innerHTML =
            '<strong>' + a[0] + ' · Sample</strong>' + esc(a[1])),
      );
    }
  }, 55);
}
function aiAction(id) {
  if (id === 'models') return pickModels(ai);
  if (id === 'send') return respond();
  if (id === 'history')
    return sheet(
      ai,
      'Chats',
      row('new', 'New chat', 'plus') +
        historyList.map((l, i) => row('restore' + i, esc(l[0].q.slice(0, 27)), 'history')).join('') +
        (!historyList.length ? '<div class="note">Start a new chat to move the current one here.</div>' : ''),
    );
  if (id === 'tools')
    return sheet(
      ai,
      'Ask AI',
      row('new', 'New chat', 'plus') +
        row('history', 'Chats', 'history') +
        row('models', 'Models', 'spark') +
        row('usage', 'Usage and cost', 'auto') +
        row('services', 'AI services', 'layers'),
    );
  if (id === 'add')
    return sheet(
      ai,
      'Add to question',
      row('file', file ? 'Remove Trip notes.txt' : 'Attach sample file', 'file') +
        row('web', 'Web search', 'search', web ? 'On' : 'Off') +
        row('saved', 'Saved prompts', 'bookmark'),
    );
  if (id === 'mic')
    return sheet(
      ai,
      'Dictation preview',
      '<div class="note">“Plan a weekend in Lisbon”</div><button class="primary" data-a="prompt0">Use sample transcript</button>',
    );
  if (id === 'saved')
    return sheet(ai, 'Saved prompts', prompts.map((s, i) => row('prompt' + i, s, 'bookmark')).join(''));
  if (id === 'usage' || id === 'services')
    return sheet(
      ai,
      id === 'usage' ? 'Usage and cost' : 'AI services',
      '<div class="note">This prototype uses sample models and has no connected services or charges.</div>',
    );
  if (id.startsWith('keep'))
    return sheet(
      ai,
      'Keep on Home?',
      '<div class="note">' + esc(getAnswer(id)) + '</div><button class="primary" data-a="pin">Add card</button>',
    );
  if (id.startsWith('copy')) {
    navigator.clipboard
      ?.writeText(getAnswer(id))
      .then(() => toast(ai, 'Answer copied'))
      .catch(() => toast(ai, 'Clipboard unavailable'));
    return;
  }
  if (ai.inert) closeSheet(ai);
  if (id.startsWith('prompt')) draft = prompts[Number(id.slice(6))];
  if (id === 'pin') {
    toast(ai, 'Card added · simulation', () => toast(ai, 'Card removed'));
    return;
  }
  if (id === 'file') file = !file;
  if (id === 'web') {
    web = !web;
    toast(ai, web ? 'Web search on · simulation' : 'Web search off');
  }
  if (id === 'new' || id.startsWith('restore')) {
    if (busy) respond();
    const next = id === 'new' ? [] : historyList.splice(Number(id.slice(7)), 1)[0];
    if (turns.length && flags['Save chats']) historyList.unshift(turns);
    turns = next;
    file = false;
    draft = '';
  }
  drawAI();
  if (id.startsWith('prompt')) ai.querySelector('textarea').focus();
}
function getAnswer(id) {
  const [i, j] = id.slice(4).split('|');
  return turns[i].answers[j][1];
}

let size = 2,
  mode = 'tile';
function menu(state) {
  mode = state;
  const locked = flags['Lock layout'];
  const sizes = ['Small', 'Medium', 'Big', 'By use'].slice(0, values.Layout === 'By use' ? 4 : 3);
  const strip = locked
    ? row('unlock', 'Unlock layout', 'lock')
    : `<div class="sizes">${sizes.map((s, i) => `<button data-a="size${i}" aria-pressed="${i === size}">${icon(['small', 'medium', 'big', 'auto'][i], 22)}${s}</button>`).join('')}</div>`;
  const header = `<div class="title hstack">${icon('calendar', 24)}<span class="grow">Calendar</span>${circle('info', 'info', 'App info')}</div>`;
  const shortcut = `<div class="shortcut hstack"><button data-a="New event" class="grow">${icon('calendar')}New event</button>${locked ? '' : circle('Pin New event', 'plus', 'Pin New event to Home')}</div>`;
  const primary =
    header +
    '<hr>' +
    shortcut +
    strip +
    row('Widgets', 'Widgets', 'grid', arrow) +
    row('more', 'More actions', 'more', arrow) +
    (locked ? '' : '<hr>' + row('remove', 'Remove from Home', 'remove'));
  const more =
    `<div class="title hstack">${circle('tile', 'back', 'Back to Calendar')}More actions</div><hr>` +
    row('Split screen', 'Split screen', 'split') +
    row('Notifications', 'Notification settings', 'bell') +
    row('Edit icon', 'Icon and name', 'image') +
    (locked ? '' : row('hide', 'Hide app', 'layers')) +
    '<hr>' +
    row('uninstall', 'Uninstall…', 'delete', '', 'danger');
  const empty = `<div class="sheet glass">${row('Create with AI', 'Create with AI', 'spark', arrow, 'creator')}${locked ? '' : row('Widgets', 'Widgets', 'grid') + row('Add', 'Add apps, folders or cards', 'plus')}${row('Appearance', 'Wallpaper and icons', 'image')}${row('Pages', 'Pages', 'layers')}${row('unlock', locked ? 'Unlock layout' : 'Lock layout', 'lock')}${row('settings', 'Launcher settings', 'home', arrow)}</div>`;
  home.classList.toggle('showing', !!state);
  home.innerHTML =
    '<div class="photo"></div>' +
    (state ? status : '') +
    (state
      ? `<div class="cover">${state === 'empty' ? empty : `<button class="tile lift" aria-label="Dismiss menu" data-a="close"></button><div class="glass pop">${state === 'more' ? more : primary}</div>`}</div>`
      : '<button class="tile" aria-label="Calendar actions" data-a="tile"></button>');
  if (!state) {
    let hold, x, y;
    home.onpointerdown = (e) => {
      x = e.clientX;
      y = e.clientY;
      hold = setTimeout(() => menu(e.target.closest('.tile') ? 'tile' : 'empty'), 460);
    };
    home.onpointermove = (e) => {
      if (Math.hypot(e.clientX - x, e.clientY - y) > 10) clearTimeout(hold);
    };
    home.onpointercancel = home.onpointerup = () => clearTimeout(hold);
  } else home.onpointerdown = null;
}
function menuAction(id) {
  if (id === 'more' || id === 'tile') return menu(id);
  if (id === 'uninstall')
    return sheet(
      home,
      'Uninstall Calendar?',
      '<div class="note">Android would ask for confirmation here. No apps will be changed in this preview.</div><button class="primary" data-a="dismiss">Cancel</button>',
    );
  if (id === 'settings') {
    category = -1;
    settings();
    $('prefs').scrollIntoView({ block: 'nearest' });
    prefs.querySelector('input').focus();
  } else if (id === 'unlock') {
    flags['Lock layout'] = !flags['Lock layout'];
    settings();
    toast(home, flags['Lock layout'] ? 'Layout locked' : 'Layout unlocked');
  } else if (id.startsWith('size')) {
    const old = size;
    size = Number(id.slice(4));
    menu('tile');
    toast(home, 'Size selected · preview only', () => {
      size = old;
      menu('tile');
    });
    return;
  } else if (id === 'remove' || id === 'hide')
    toast(home, (id === 'hide' ? 'Hidden' : 'Removed') + ' · simulation', () => menu('tile'));
  else if (id !== 'close') toast(home, ({ info: 'App info' }[id] || id) + ' · preview only');
  menu('');
}
for (const el of [prefs, ai, home]) {
  el.parentElement.addEventListener('click', (e) => {
    const id = e.target.closest('[data-a]')?.dataset.a;
    if (!id) {
      if (el === home && e.target.matches('.content>.cover')) menu('');
      return;
    }
    if (id === 'dismiss') return closeSheet(el);
    if (id.startsWith('model') && id !== 'models') {
      const i = Number(id.slice(5));
      if (chosen.includes(i)) {
        if (chosen.length === 1) return toast(el, 'Choose another model first');
        chosen = chosen.filter((x) => x !== i);
      } else chosen.push(i);
      pickModels(el);
      drawAI();
      if (category < 0) indexRows();
      return;
    }
    if (el === prefs) settingAction(id);
    if (el === ai) aiAction(id);
    if (el === home) menuAction(id);
  });
  el.parentElement.addEventListener('keydown', (e) => {
    if (el === home && e.key === 'F10' && e.shiftKey) {
      e.preventDefault();
      menu('empty');
      return;
    }
    if (e.key !== 'Escape') return;
    if (el.inert) closeSheet(el);
    else if (el === home) menu(mode === 'more' ? 'tile' : '');
    else if (el === prefs && category >= 0) settingAction('back');
    else e.target.blur();
  });
}
function solid() {
  document.body.classList.toggle('solid', flags['Reduce transparency']);
  $('solid').setAttribute('aria-pressed', flags['Reduce transparency']);
}
$('solid').onclick = () => {
  flags['Reduce transparency'] = !flags['Reduce transparency'];
  solid();
  if (category === 1) settings();
};
for (const key of ['dark', 'light'])
  $(key).onclick = () => {
    document.body.classList.toggle('light', key === 'light');
    for (const k of ['dark', 'light']) $(k).setAttribute('aria-pressed', key === k);
  };
$('reset').onclick = () => location.reload();
settings();
drawAI();
menu('tile');
