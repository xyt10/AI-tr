// 译声管理后台。没有构建步骤、没有第三方库：就是这一个文件。
// 页面上所有来自服务器的文字都用 textContent 写入，从不拼 HTML。
'use strict';

const $ = (id) => document.getElementById(id);

/** OpenAI gpt-realtime-translate 的单价，只用来估算费用。 */
const DOLLARS_PER_MINUTE = 0.034;
const PAGE_SIZE = 50;
const REFRESH_MS = 30_000;

// region 登录状态与请求

const STORAGE_KEY = 'yisheng-admin';

/** 令牌放在 sessionStorage：只在这个标签页里有效，关掉标签页就没了。 */
function loadTokens() {
  try {
    return JSON.parse(sessionStorage.getItem(STORAGE_KEY) ?? 'null');
  } catch {
    return null;
  }
}
function saveTokens(next) {
  tokens = next;
  try {
    if (next) sessionStorage.setItem(STORAGE_KEY, JSON.stringify(next));
    else sessionStorage.removeItem(STORAGE_KEY);
  } catch {
    // 存不进去（例如隐私模式）也没关系，只是刷新页面后要重新登录。
  }
}
let tokens = loadTokens();

class ApiError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

async function request(method, path, body, accessToken) {
  let response;
  try {
    response = await fetch(path, {
      method,
      headers: {
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
        ...(accessToken ? { Authorization: `Bearer ${accessToken}` } : {}),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError(0, 'network', '连不上服务器，请检查网络后重试');
  }
  if (response.status === 204) return null;

  const json = await response.json().catch(() => null);
  if (!response.ok) {
    throw new ApiError(
      response.status,
      json?.error?.code ?? `http_${response.status}`,
      json?.error?.message ?? `请求失败（${response.status}）`,
    );
  }
  return json;
}

let refreshing = null;
/** 同时有几个请求撞上令牌过期时，只换一次。 */
function refreshTokens() {
  refreshing ??= request('POST', '/auth/refresh', { refreshToken: tokens.refreshToken })
    .then((pair) => saveTokens({ accessToken: pair.accessToken, refreshToken: pair.refreshToken }))
    .finally(() => {
      refreshing = null;
    });
  return refreshing;
}

/** 带登录令牌的请求。令牌过期时自动换新的再试一次；换不了就回到登录页。 */
async function api(method, path, body) {
  if (!tokens) throw new ApiError(401, 'unauthorized', '请先登录');
  try {
    return await request(method, path, body, tokens.accessToken);
  } catch (error) {
    if (error.status !== 401) throw error;
  }
  try {
    await refreshTokens();
  } catch (error) {
    if (error.status === 401) {
      showLogin('登录已过期，请重新登录');
      throw new ApiError(401, 'session_expired', '登录已过期，请重新登录');
    }
    throw error;
  }
  return request(method, path, body, tokens.accessToken);
}

// endregion

// region 小工具

function el(tag, options = {}, children = []) {
  const node = document.createElement(tag);
  if (options.class) node.className = options.class;
  if (options.text !== undefined) node.textContent = options.text;
  if (options.title) node.title = options.title;
  for (const child of children) if (child) node.append(child);
  return node;
}

function svg(tag, attributes = {}) {
  const node = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [name, value] of Object.entries(attributes)) node.setAttribute(name, String(value));
  return node;
}

/** 秒 → “12.5”这样的分钟数。不到 100 分钟保留一位小数。 */
function minutes(seconds) {
  const value = seconds / 60;
  if (value === 0) return '0';
  if (value < 100) return value.toFixed(1).replace(/\.0$/, '');
  return Math.round(value).toLocaleString('zh-CN');
}

function dollars(seconds) {
  return `$${((seconds / 60) * DOLLARS_PER_MINUTE).toFixed(2)}`;
}

/** 本地时区的 2026-11-30，和用量日期写成同一种样子。 */
function dateText(iso) {
  const date = new Date(iso);
  const pad = (value) => String(value).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

function dateTimeText(iso) {
  return `${dateText(iso)} ${new Date(iso).toLocaleTimeString('zh-CN', { hour12: false })}`;
}

function show(node, visible) {
  node.hidden = !visible;
}

function setError(node, message) {
  node.textContent = message ?? '';
  show(node, Boolean(message));
}

/** 进度条：快到上限时变成警示色，到了上限变成红色。 */
function setMeter(meter, used, limit) {
  const ratio = limit > 0 ? Math.min(1, used / limit) : used > 0 ? 1 : 0;
  meter.firstElementChild.style.width = `${(ratio * 100).toFixed(1)}%`;
  meter.classList.toggle('danger', ratio >= 1);
  meter.classList.toggle('warning', ratio >= 0.8 && ratio < 1);
}

function badges(user) {
  const list = el('span', { class: 'badges' });
  if (user.isAdmin) list.append(el('span', { class: 'badge admin', text: '管理员' }));
  if (user.disabledAt) list.append(el('span', { class: 'badge disabled', text: '已封禁' }));
  if (user.online > 0) list.append(el('span', { class: 'badge online', text: '传译中' }));
  if (user.customLimitSeconds !== null) list.append(el('span', { class: 'badge', text: '单独额度' }));
  return list;
}

function userName(user) {
  return user.email ?? user.displayName ?? '（Apple 登录，未提供邮箱）';
}

// endregion

// region 图表

const tooltip = $('tooltip');

function showTooltip(target, title, lines) {
  tooltip.replaceChildren(el('strong', { text: title }), ...lines.map((line) => el('div', { text: line })));
  show(tooltip, true);
  const box = target.getBoundingClientRect();
  const size = tooltip.getBoundingClientRect();
  const left = Math.min(window.innerWidth - size.width - 8, Math.max(8, box.left + box.width / 2 - size.width / 2));
  tooltip.style.left = `${left}px`;
  tooltip.style.top = `${Math.max(8, box.top - size.height - 6)}px`;
}

/** 把最大值向上取成一个整齐的刻度上限。 */
function niceCeiling(value) {
  if (value <= 0) return 1;
  const magnitude = 10 ** Math.floor(Math.log10(value));
  for (const step of [1, 2, 3, 4, 5, 6, 8, 10]) {
    if (value <= step * magnitude) return step * magnitude;
  }
  return 10 * magnitude;
}

/**
 * 每日用量的柱状图。只有一组数据，所以只用一种颜色，也不需要图例。
 * @param {HTMLElement} container
 * @param {{day: string, seconds: number, users?: number}[]} days
 */
function drawChart(container, days) {
  const width = container.clientWidth;
  const height = container.clientHeight;
  if (!width || !height) return;

  const total = days.reduce((sum, day) => sum + day.seconds, 0);
  if (total === 0) {
    container.replaceChildren(el('div', { class: 'chart-empty', text: '这 30 天还没有用量' }));
    return;
  }

  const margin = { top: 16, right: 4, bottom: 22, left: 36 };
  const plotWidth = width - margin.left - margin.right;
  const plotHeight = height - margin.top - margin.bottom;
  const top = niceCeiling(Math.max(...days.map((day) => day.seconds / 60)));
  const band = plotWidth / days.length;
  const barWidth = Math.max(2, Math.min(24, band - 2));
  const y = (value) => margin.top + plotHeight * (1 - value / top);

  const root = svg('svg', { width, height, role: 'img' });
  root.setAttribute('aria-label', `近 30 天每日用量柱状图，合计 ${minutes(total)} 分钟。详细数字见下方的数据表。`);

  for (const tick of [0, top / 2, top]) {
    root.append(
      svg('line', { class: 'grid', x1: margin.left, x2: width - margin.right, y1: y(tick), y2: y(tick) }),
    );
    const label = svg('text', { class: 'axis', x: margin.left - 6, y: y(tick) + 4, 'text-anchor': 'end' });
    label.textContent = String(Number(tick.toFixed(2)));
    root.append(label);
  }

  const peak = days.reduce((best, day) => (day.seconds > best.seconds ? day : best), days[0]);
  days.forEach((day, index) => {
    const value = day.seconds / 60;
    const center = margin.left + band * index + band / 2;
    const barHeight = value > 0 ? Math.max(2, plotHeight * (value / top)) : 0;

    if (barHeight > 0) {
      // 顶端圆角、底端贴着基线保持方角。
      const radius = Math.min(4, barWidth / 2, barHeight);
      const left = center - barWidth / 2;
      const base = margin.top + plotHeight;
      root.append(
        svg('path', {
          class: 'bar',
          d: `M${left},${base} V${base - barHeight + radius} Q${left},${base - barHeight} ${left + radius},${base - barHeight}
              H${left + barWidth - radius} Q${left + barWidth},${base - barHeight} ${left + barWidth},${base - barHeight + radius} V${base} Z`,
        }),
      );
    }

    // 只给最高的那天标数字，其余的看悬停提示，免得满图都是字。
    if (day === peak && container.clientHeight > 160) {
      const label = svg('text', { class: 'value', x: center, y: y(value) - 5, 'text-anchor': 'middle' });
      label.textContent = minutes(day.seconds);
      root.append(label);
    }

    // 每 5 天标一个日期，最后一天（今天）一定标。
    if ((days.length - 1 - index) % 5 === 0) {
      const label = svg('text', { class: 'axis', x: center, y: height - 6, 'text-anchor': 'middle' });
      label.textContent = day.day.slice(5);
      root.append(label);
    }

    // 悬停区域是整列，比柱子本身好点中得多。
    const hit = svg('rect', {
      class: 'hit',
      x: margin.left + band * index,
      y: margin.top,
      width: band,
      height: plotHeight,
    });
    const lines = [`${minutes(day.seconds)} 分钟`];
    if (day.users !== undefined) lines.push(`${day.users} 人使用`);
    // 不让每根柱子都成为 Tab 键的停靠点（30 根柱子要按 30 下才过得去）；
    // 用键盘或读屏的人看图表下方的数据表。
    hit.addEventListener('pointerenter', () => showTooltip(hit, day.day, lines));
    hit.addEventListener('pointerleave', () => show(tooltip, false));
    root.append(hit);
  });

  container.replaceChildren(root);
}

// endregion

// region 概览

let overview = null;

function renderOverview() {
  const { usage, users, sessions, days } = overview;
  $('admin-email').textContent = overview.admin.email ?? '';

  $('tile-usage').textContent = minutes(usage.todaySeconds);
  $('tile-usage-unit').textContent =
    usage.globalLimitSeconds > 0 ? `/ ${minutes(usage.globalLimitSeconds)} 分钟` : '分钟';
  const meter = $('tile-usage-meter');
  show(meter, usage.globalLimitSeconds > 0);
  if (usage.globalLimitSeconds > 0) setMeter(meter, usage.todaySeconds, usage.globalLimitSeconds);
  $('tile-usage-note').textContent =
    `约 ${dollars(usage.todaySeconds)}` +
    (usage.globalLimitSeconds > 0
      ? ` · 全站上限的 ${Math.round((usage.todaySeconds / usage.globalLimitSeconds) * 100)}%`
      : ' · 没有设全站上限');

  $('tile-sessions').textContent = String(sessions.active);
  $('tile-sessions-note').textContent = sessions.active > 0 ? `来自 ${sessions.users} 位用户` : '现在没有人在用';

  $('tile-users').textContent = users.total.toLocaleString('zh-CN');
  $('tile-users-note').textContent = `今天 ${users.activeToday} 人用过 · 新注册 ${users.newToday} 人`;

  $('tile-disabled').textContent = String(users.disabled);
  $('tile-disabled-note').textContent = `每人默认额度 ${minutes(usage.defaultLimitSeconds)} 分钟 / 天`;

  const total = days.reduce((sum, day) => sum + day.seconds, 0);
  $('chart-summary').textContent = `合计 ${minutes(total)} 分钟，约 ${dollars(total)}。日期按 UTC。`;
  drawChart($('usage-chart'), days);

  $('chart-table').replaceChildren(
    ...[...days].reverse().map((day) =>
      el('tr', {}, [
        el('td', { text: day.day }),
        el('td', { class: 'num', text: minutes(day.seconds) }),
        el('td', { class: 'num', text: String(day.users) }),
      ]),
    ),
  );
}

// endregion

// region 用户列表

const list = { q: '', status: 'all', sort: 'created', offset: 0, total: 0 };

function renderUsers(users) {
  $('users').replaceChildren(
    ...users.map((user) => {
      const meter = el('div', { class: 'meter' }, [el('span')]);
      setMeter(meter, user.todaySeconds, user.limitSeconds);

      const manage = el('button', { text: '管理' });
      manage.type = 'button';
      manage.setAttribute('aria-label', `管理 ${userName(user)}`);

      const row = el('tr', {}, [
        el('td', { class: 'who' }, [
          el('div', { class: 'email', text: userName(user) }),
          el('div', { class: 'sub' }, [badges(user)]),
        ]),
        el('td', { class: 'usage' }, [
          el('div', { class: 'num', text: `${minutes(user.todaySeconds)} / ${minutes(user.limitSeconds)} 分钟` }),
          meter,
        ]),
        el('td', { class: 'num', text: `${minutes(user.monthSeconds)} 分钟` }),
        el('td', { class: 'nowrap hide-narrow', text: user.lastActiveDay ?? '从未使用' }),
        el('td', { class: 'nowrap hide-narrow', text: dateText(user.createdAt) }),
        el('td', { class: 'num' }, [manage]),
      ]);
      row.addEventListener('click', () => openUser(user.id));
      return row;
    }),
  );
  show($('users-empty'), users.length === 0);

  const from = list.total === 0 ? 0 : list.offset + 1;
  const to = Math.min(list.offset + PAGE_SIZE, list.total);
  $('pager-info').textContent = `第 ${from}–${to} 位，共 ${list.total} 位`;
  $('prev').disabled = list.offset === 0;
  $('next').disabled = to >= list.total;
}

async function loadUsers() {
  const params = new URLSearchParams({
    q: list.q,
    status: list.status,
    sort: list.sort,
    offset: String(list.offset),
    limit: String(PAGE_SIZE),
  });
  const page = await api('GET', `/admin/api/users?${params}`);
  list.total = page.total;
  // 翻到后面几页时用户被删光了：退回最后一页有内容的位置。
  if (page.users.length === 0 && list.offset > 0) {
    list.offset = Math.max(0, Math.floor((page.total - 1) / PAGE_SIZE) * PAGE_SIZE);
    return loadUsers();
  }
  renderUsers(page.users);
}

async function reload() {
  try {
    const [next] = await Promise.all([api('GET', '/admin/api/overview'), loadUsers()]);
    overview = next;
    renderOverview();
    setError($('page-error'), null);
  } catch (error) {
    if (error.code === 'forbidden') return signOut('此账号没有管理员权限');
    if (error.code !== 'session_expired') setError($('page-error'), error.message);
  }
}

// endregion

// region 单个用户

const dialog = $('user-dialog');
let current = null;

function fact(label, value) {
  const dd = el('dd');
  dd.append(value);
  return [el('dt', { text: label }), dd];
}

function renderUser(detail) {
  current = detail.user;
  const user = current;

  $('user-title').textContent = userName(user);
  $('user-badges').replaceChildren(...badges(user).childNodes);

  const signIn = [user.hasPassword && '邮箱密码', user.appleLinked && 'Apple'].filter(Boolean).join('、');
  $('user-facts').replaceChildren(
    ...fact('今日用量', `${minutes(user.todaySeconds)} / ${minutes(user.limitSeconds)} 分钟`),
    ...fact('近 30 天', `${minutes(user.monthSeconds)} 分钟（约 ${dollars(user.monthSeconds)}）`),
    ...fact('最近使用', user.lastActiveDay ?? '从未使用'),
    ...fact('注册时间', dateTimeText(user.createdAt)),
    ...fact('登录方式', signIn || '—'),
    ...(user.displayName ? fact('昵称', user.displayName) : []),
    ...(user.disabledAt ? fact('封禁时间', dateTimeText(user.disabledAt)) : []),
    ...fact('用户 ID', el('code', { text: user.id })),
  );

  drawChart($('user-chart'), detail.days);

  const defaultMinutes = minutes(overview.usage.defaultLimitSeconds);
  $('limit-input').value = user.customLimitSeconds === null ? '' : String(user.customLimitSeconds / 60);
  $('limit-input').placeholder = defaultMinutes;
  $('limit-reset').disabled = user.customLimitSeconds === null;
  $('limit-note').textContent =
    (user.customLimitSeconds === null
      ? `现在用的是默认额度 ${defaultMinutes} 分钟。`
      : `已单独设置，默认是 ${defaultMinutes} 分钟。`) +
    '填 0 表示完全不能传译；全站每日上限对所有人都有效。';

  const toggle = $('toggle-disabled');
  toggle.textContent = user.disabledAt ? '解除封禁' : '封禁账号';
  toggle.className = user.disabledAt ? '' : 'danger';
  toggle.disabled = user.isAdmin;
  $('delete-user').disabled = user.isAdmin;
  $('danger-note').textContent = user.isAdmin
    ? '管理员账号不能在这里封禁或删除。'
    : user.disabledAt
      ? '封禁期间这个账号不能登录，也不能传译。'
      : '封禁后对方会立刻被踢下线、不能再登录，数据保留，可以随时解封。';

  show($('delete-confirm'), false);
  show($('danger-actions'), true);
  setError($('user-error'), null);
}

async function openUser(id) {
  try {
    const detail = await api('GET', `/admin/api/users/${encodeURIComponent(id)}`);
    // 先打开弹窗再填内容：弹窗打开之后才有宽度，图表才画得出来。
    if (!dialog.open) dialog.showModal();
    renderUser(detail);
  } catch (error) {
    if (error.code !== 'session_expired') setError($('page-error'), error.message);
  }
}

/** 改完一个用户后：弹窗里显示新状态，背后的列表和概览也跟着更新。 */
async function changeUser(body) {
  const id = current.id;
  try {
    await api('PATCH', `/admin/api/users/${encodeURIComponent(id)}`, body);
    renderUser(await api('GET', `/admin/api/users/${encodeURIComponent(id)}`));
    void reload();
  } catch (error) {
    setError($('user-error'), error.message);
  }
}

$('limit-form').addEventListener('submit', (event) => {
  event.preventDefault();
  const raw = $('limit-input').value.trim();
  if (raw === '') return void changeUser({ dailyLimitMinutes: null });
  const value = Number(raw);
  if (!Number.isInteger(value) || value < 0 || value > 1440) {
    return setError($('user-error'), '额度请填 0 到 1440 之间的整数分钟');
  }
  void changeUser({ dailyLimitMinutes: value });
});
$('limit-reset').addEventListener('click', () => void changeUser({ dailyLimitMinutes: null }));
$('toggle-disabled').addEventListener('click', () => void changeUser({ disabled: !current.disabledAt }));

$('delete-user').addEventListener('click', () => {
  $('delete-text').textContent =
    `确认删除 ${userName(current)}？账号和全部用量记录会被清掉，无法恢复。` +
    '删除后这个邮箱可以重新注册——只是想禁止对方使用的话，请改用封禁。';
  show($('danger-actions'), false);
  show($('delete-confirm'), true);
});
$('delete-no').addEventListener('click', () => {
  show($('delete-confirm'), false);
  show($('danger-actions'), true);
});
$('delete-yes').addEventListener('click', async () => {
  try {
    await api('DELETE', `/admin/api/users/${encodeURIComponent(current.id)}`);
    dialog.close();
    void reload();
  } catch (error) {
    setError($('user-error'), error.message);
  }
});

$('user-close').addEventListener('click', () => dialog.close());
// 点弹窗外面的暗色区域也能关掉。
dialog.addEventListener('click', (event) => {
  if (event.target === dialog) dialog.close();
});
dialog.addEventListener('close', () => {
  current = null;
  show(tooltip, false);
});

// endregion

// region 登录、退出与页面事件

function showLogin(message) {
  saveTokens(null);
  if (dialog.open) dialog.close();
  show($('app'), false);
  show($('login'), true);
  setError($('login-error'), message);
  $('login-password').value = '';
}

async function signOut(message) {
  const refreshToken = tokens?.refreshToken;
  showLogin(message);
  // 让服务器把这次登录作废；失败了也无妨，标签页里已经没有令牌了。
  if (refreshToken) await request('POST', '/auth/logout', { refreshToken }).catch(() => {});
}

async function showApp() {
  show($('login'), false);
  show($('app'), true);
  await reload();
}

$('login-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const submit = $('login-submit');
  submit.disabled = true;
  setError($('login-error'), null);
  try {
    const session = await request('POST', '/auth/login', {
      email: $('login-email').value,
      password: $('login-password').value,
    });
    saveTokens({ accessToken: session.accessToken, refreshToken: session.refreshToken });
    await showApp();
  } catch (error) {
    setError($('login-error'), error.message);
  } finally {
    submit.disabled = false;
  }
});

$('logout').addEventListener('click', () => void signOut(null));
$('refresh').addEventListener('click', () => void reload());

let searchTimer = null;
$('search').addEventListener('input', (event) => {
  clearTimeout(searchTimer);
  searchTimer = setTimeout(() => {
    list.q = event.target.value.trim();
    list.offset = 0;
    void reload();
  }, 250);
});
for (const key of ['status', 'sort']) {
  $(key).addEventListener('change', (event) => {
    list[key] = event.target.value;
    list.offset = 0;
    void reload();
  });
}
$('prev').addEventListener('click', () => {
  list.offset = Math.max(0, list.offset - PAGE_SIZE);
  void reload();
});
$('next').addEventListener('click', () => {
  list.offset += PAGE_SIZE;
  void reload();
});

// 窗口宽度变了，图表按新宽度重画。
new ResizeObserver(() => {
  if (overview) drawChart($('usage-chart'), overview.days);
}).observe($('usage-chart'));

// 页面开着的时候每半分钟自动更新一次；正在操作某个用户时不打扰。
setInterval(() => {
  if (tokens && !$('app').hidden && !dialog.open && document.visibilityState === 'visible') void reload();
}, REFRESH_MS);

if (tokens) void showApp();
else showLogin(null);

// endregion
