/* Interactive administration fixtures for the offline design review. */
window.reviewAdmin = (() => {
  const audiences = ['workspace-api', 'reports-api'];
  const palette = { '#126458': '青绿', '#2259AA': '深蓝', '#713D84': '梅紫' };
  const marks = { 'J': 'J 字标', '◆': '菱形', '●': '圆形', '▲': '三角形' };
  const baseBrand = { name: 'JAuth Hub', mark: 'J', color: '#126458' };
  const initialProvider = { name: 'GitHub', kind: 'GitHub', issuer: 'https://github.com', enabled: true, version: 1 };
  const oidcIssuers = [
    ['https://id.example.invalid', '公开演示身份提供方'],
    ['https://sso.corp.example.invalid', '企业 A · 部署方已放行，企业 CA 已配置'],
    ['https://unknown.corp.example.invalid', '企业 B · 内网地址未获部署方放行']
  ];

  function model(s) {
    if (!s.reviewOperations) {
      s.reviewOperations = {
        selected: 0, brand: { ...baseBrand }, providers: [{ ...initialProvider }], providerEditor: null,
        pending: null, shown: null, auditType: '', keyword: '', day: '', reportScopeEnabled: true,
        target: { name: '林小满', status: '正常', ownsApp: true, requested: true },
        rows: [
          { time: '2026-11-30 09:12', kind: '应用', who: '演示开发者', what: '登记工作台演示应用' },
          { time: '2026-11-29 14:07', kind: '配置', who: '部署管理员', what: '加载 Google 部署配置' },
          { time: '2026-11-28 16:35', kind: '账号', who: '林小满', what: '提交账号删除申请' }
        ]
      };
    }
    return s.reviewOperations;
  }

  const control = (label, action, value = '', primary = false, disabled = false) =>
    `<button type="button" data-admin-review="${esc(action)}" data-ref="${esc(value)}"${primary ? ' class="primary"' : ''}${disabled ? ' disabled' : ''}>${esc(label)}</button>`;
  const field = (label, id, contents) => `<div class="field"><label for="${id}">${esc(label)}</label>${contents}</div>`;
  const textInput = (id, value, max = 80) => `<input type="text" id="${id}" maxlength="${max}" value="${esc(value)}" autocomplete="off">`;
  const select = (id, items, selected) => `<select id="${id}">${items.map(([v, label]) =>
    `<option value="${esc(v)}"${v === selected ? ' selected' : ''}>${esc(label)}</option>`).join('')}</select>`;
  const val = id => document.getElementById(id)?.value.trim() || '';
  const checkbox = id => Boolean(document.getElementById(id)?.checked);
  const cardRow = (name, description, aside = '') => `<div class="row"><div><strong>${esc(name)}</strong><small>${esc(description)}</small></div><div>${aside}</div></div>`;
  const badge = name => `<span class="badge">${esc(name)}</span>`;
  const clientId = index => 'demo-client-' + (Number(index) + 1);
  const record = (s, kind, what) => {
    const d = model(s);
    d.rows.unshift({ time: '2026-12-01 ' + new Date().toTimeString().slice(0, 5), kind,
      who: s.area === 'admin' ? '部署管理员' : '演示开发者', what });
    s.notice = what;
  };

  function appAt(s, index) {
    const app = s.apps[index];
    if (app && !app.review) {
      app.review = { redirect: 'https://workspace.example.invalid/callback', aud: audiences[0],
        scopes: ['openid', 'profile'], stage: 'active', generation: 1, count: app.type === 'public' ? 0 : 1 };
    }
    if (index === 0 && app?.type === 'confidential' && app.review.stage === 'active') {
      app.review.count = s.secrets;
      app.review.generation = s.secretGeneration;
    }
    return app;
  }

  function clearFormError(message) {
    const el = document.getElementById('admin-form-feedback');
    if (el) { el.textContent = message; el.focus(); }
  }
  const feedback = '<p id="admin-form-feedback" class="muted" role="alert" tabindex="-1"></p>';
  const cardActions = html => `<div class="button-row">${html}</div>`;
  function developerApps(s) {
    return title('我的应用', `可创建 ${s.quota} 个应用，已使用 ${s.apps.length} 个。`, navButton('创建应用', 'create', 'developer'))
      + '<div class="card">' + (s.apps.map((entry, i) => {
        const a = appAt(s, i);
        return cardRow(entry.name, `${clientId(i)} · ${a.type === 'public' ? '公开客户端' : '机密客户端'} · ${a.review.aud}`,
          control('查看详情', 'detail', i) + ' ' + control('凭据', 'credentials', i));
      }).join('') || '<p>还没有登记应用。</p>') + '</div>';
  }

  function appForm(s, editing) {
    const d = model(s), a = editing && appAt(s, d.selected);
    if (editing && !a) return developerApps(s);
    const r = a?.review;
    return title(editing ? '应用详情' : '创建应用', editing ? `${clientId(d.selected)} · 当前账号拥有的应用` : '登记业务系统回调地址、目标 API 和接入权限。')
      + `<div class="card">${field('应用名称', 'ar-name', textInput('ar-name', a?.name || '', 48))}
        ${editing ? cardRow('客户端类型', a.type === 'public' ? '公开客户端 · S256 PKCE' : '机密客户端 · S256 PKCE')
          : field('客户端类型', 'ar-type', select('ar-type', [['confidential', '机密客户端 · 有业务后端'], ['public', '公开客户端 · 浏览器应用']], 'confidential'))}
        ${field('精确回调地址', 'ar-callback', textInput('ar-callback', r?.redirect || 'https://workspace.example.invalid/callback', 240))}
        <small>使用完整 HTTPS 地址。浏览器授权请求须与登记值精确匹配。</small>
        ${field('目标 API（单一受众）', 'ar-aud', select('ar-aud', audiences.map(v => [v, v]), r?.aud || audiences[0]))}
        <fieldset><legend>申请权限</legend>${['openid','profile','email'].map(v => `<label class="check"><input type="checkbox" id="ar-scope-${v}" ${(r?.scopes || ['openid']).includes(v) ? 'checked' : ''} ${v === 'openid' ? 'disabled' : ''}><span>${v}</span></label>`).join('')}</fieldset>
        ${feedback}${cardActions(control(editing ? '保存应用信息' : '创建应用', editing ? 'save-app' : 'create-app', '', true)
          + (editing ? control('管理凭据', 'credentials', d.selected) : '') + navButton('返回应用列表', 'apps', 'developer'))}</div>`;
  }

  function validRedirect(raw) {
    try {
      const url = new URL(raw);
      const loopback = ['127.0.0.1', '[::1]', 'localhost'].includes(url.hostname);
      return (url.protocol === 'https:' || (loopback && url.protocol === 'http:'))
        && !url.username && !url.password && !raw.includes('#') && !raw.includes('*') && !/\s/.test(raw);
    } catch { return false; }
  }

  function saveApp(s, editing) {
    const d = model(s), name = val('ar-name'), redirect = val('ar-callback'), aud = val('ar-aud');
    if (!name || !validRedirect(redirect) || !audiences.includes(aud)) {
      clearFormError('请填写应用名称，并登记有效、无通配符和片段的精确回调地址。'); return;
    }
    if (!editing && s.apps.length >= s.quota) { clearFormError('已达到应用数量上限。'); return; }
    if (editing && !appAt(s, d.selected)) return;
    if (!editing) {
      s.apps.push({ name, type: val('ar-type') === 'public' ? 'public' : 'confidential' });
      d.selected = s.apps.length - 1;
    }
    const a = appAt(s, d.selected);
    a.name = name;
    Object.assign(a.review, { redirect, aud, scopes: ['openid', ...['profile','email'].filter(v => checkbox('ar-scope-' + v))] });
    record(s, '应用', `${editing ? '已更新' : '已登记'}应用「${name}」`);
    if (!editing && a.type === 'confidential') {
      if (d.selected === 0) { s.secrets = 1; s.secretGeneration = 1; }
      d.shown = { index: d.selected, generation: 1 };
    }
    s.page = !editing && a.type === 'confidential' ? 'credentials' : 'apps';
    render();
  }

  function showCredential(s) {
    const d = model(s), a = appAt(s, d.selected);
    if (!a) return developerApps(s);
    const r = a.review;
    let html = title('应用凭据', `${esc(a.name)} · ${clientId(d.selected)}`, control('应用详情', 'detail', d.selected));
    if (a.type === 'public') return html + '<div class="card"><h3>公开客户端</h3><p>本应用使用授权码和 S256 PKCE，无需应用密钥。</p></div>';
    if (d.shown?.index === d.selected) html += `<section class="card"><h3>本次生成的演示凭据</h3><p>此面板关闭后只显示凭据状态。</p>
      <code>DEMO-ONLY-CLIENT-${d.selected + 1}-V${d.shown.generation}</code>${cardActions(control('已记录，关闭展示', 'hide-secret', '', true))}</section>`;
    const active = r.stage === 'active';
    return html + '<section class="card"><h3>凭据状态</h3>'
      + (r.count ? cardRow('当前凭据 · v' + r.generation, active ? '已配置 · 保存后不可回读' : '应用停用中') : cardRow('无有效凭据', '旧凭据已永久作废。'))
      + (r.count === 2 ? cardRow('旧凭据 · v' + (r.generation - 1), '例行轮转后重叠有效 24 小时') : '')
      + cardActions(control('轮转凭据', 'start-rotate', '', true, !active || r.count >= 2)
        + (r.count === 2 ? control('演示重叠期结束', 'expire') : ''))
      + '</section>' + incidentCard(s, d.selected);
  }

  function incidentCard(s, i) {
    const a = appAt(s, i), r = a.review;
    if (a.type === 'public') return '';
    const states = { active: ['报告凭据泄露', 'incident'], disabled: ['生成替换凭据', 'replace'],
      replaced: ['确认处置并恢复', 'resume'] };
    const [label, op] = states[r.stage];
    return '<section class="card"><h3>凭据泄露处置</h3>' + cardRow(
      { active: '应用运行中', disabled: '应用已停用 · 待替换', replaced: '新凭据已配置 · 待恢复' }[r.stage],
      '报告泄露后立即停用应用，撤销该应用全部用户的令牌与未兑换授权码。', control(label, 'start-' + op, i)) + '</section>';
  }

  function providers(s) {
    const d = model(s);
    if (d.providerEditor !== null) return providerEditor(s);
    return title('上游登录配置', '查看身份来源、连接状态与配置的维护方式。', control('新增可信 OIDC', 'provider-new'))
      + '<div class="card">' + d.providers.map((p, i) => cardRow(p.name, `${p.kind} · 网页维护 · ${p.enabled ? '已启用' : '已停用'} · 凭据已配置`,
        control('编辑配置', 'provider-edit', i))).join('') + cardRow('Google', '部署引用 · 已启用 · 凭据由部署方挂载', control('查看只读配置', 'provider-read')) + '</div>';
  }

  function providerEditor(s) {
    const e = model(s).providerEditor;
    if (e.mode === 'readonly') return title('Google 登录配置', '由部署方维护') + '<div class="card">'
      + cardRow('Issuer', 'https://accounts.google.com') + cardRow('凭据来源', '外部密钥引用 · 已配置', badge('只读'))
      + cardActions(control('返回提供方列表', 'provider-back')) + '</div>';
    return title(e.mode === 'new' ? '新增可信 OIDC' : '编辑上游配置', '秘密字段仅显示配置状态，登记新身份来源后独立建立绑定。')
      + `<section class="card">${field('显示名称', 'ar-provider-name', textInput('ar-provider-name', e.name, 48))}
      ${e.mode === 'new' ? field('演示 Issuer', 'ar-issuer', select('ar-issuer', oidcIssuers, e.issuer)) : cardRow('已绑定身份来源', e.issuer, badge('固定'))}
      ${field('应用凭据', 'ar-secret-mode', select('ar-secret-mode', e.mode === 'new' ? [['replace','生成演示凭据']] : [['keep','保留已配置凭据'],['replace','替换为演示凭据']], e.secret))}
      <label class="check"><input type="checkbox" id="ar-enabled" ${e.enabled ? 'checked' : ''}><span>启用此登录方式</span></label>
      <small>企业内网 issuer 须由部署方放行，并通过 HTTPS 和受信任 CA 检查。</small>
      ${e.checked ? note('上一次模拟连接检查已通过。保存时再次核对配置。') : ''}${feedback}
      ${cardActions(control('模拟检查连接', 'provider-test') + control('审核并保存', 'provider-save', '', true) + control('取消', 'provider-back'))}</section>`;
  }

  function captureProvider(s) {
    const e = model(s).providerEditor;
    if (!e || e.mode === 'readonly') return false;
    e.name = val('ar-provider-name'); e.secret = val('ar-secret-mode'); e.enabled = checkbox('ar-enabled');
    if (e.mode === 'new') e.issuer = val('ar-issuer');
    e.checked = false;
    if (!e.name) { clearFormError('请填写显示名称。'); return false; }
    if (e.mode === 'new' && !oidcIssuers.slice(0,2).some(([u]) => u === e.issuer)) {
      clearFormError('内网地址未获部署方放行，现行配置仍有效。'); return false;
    }
    if (e.mode === 'new' && model(s).providers.some(p => p.issuer === e.issuer)) {
      clearFormError('该身份来源已登记，可返回列表编辑。'); return false;
    }
    e.checked = true;
    return true;
  }

  function settings(s) {
    const toggles = [['localSignup','允许本地自助注册'],['externalSignup','允许第三方首次开户'],['devOpen','允许正常用户创建应用']];
    return title('注册与部署策略', '本地注册和第三方首次开户分别生效。') + '<section class="card"><h3>账号准入</h3>'
      + toggles.map(([key,label]) => `<label class="check"><input type="checkbox" data-admin-setting="${key}" ${s[key] ? 'checked' : ''}><span>${label}</span></label>`).join('')
      + field('邮件策略', 'ar-mail', '<select id="ar-mail" data-admin-setting="mailPolicy"><option value="required"' + (s.mailPolicy === 'required' ? ' selected' : '') + '>要求验证邮箱</option><option value="none"' + (s.mailPolicy === 'none' ? ' selected' : '') + '>内网无邮件</option></select>')
      + '</section><section class="card">' + cardRow('品牌外观', model(s).brand.name + ' · 简体中文', control('编辑品牌', 'brand-open')) + '</section>';
  }

  function brandPage(s) {
    const b = model(s).brand;
    return title('品牌外观', '系统名称、标志和主题色显示在统一认证入口。')
      + `<div class="card">${field('系统名称','ar-brand-name',textInput('ar-brand-name', b.name, 32))}
        ${field('演示标志','ar-mark', select('ar-mark', Object.entries(marks), b.mark))}
        ${field('主题色','ar-color', select('ar-color', Object.entries(palette), b.color))}
        ${feedback}${cardActions(control('保存并预览','brand-save','',true) + navButton('返回策略','settings','admin'))}</div>
        <section class="card"><h3>当前品牌</h3><p style="color:${b.color}"><strong>${esc(b.mark)}　${esc(b.name)}</strong></p></section>`;
  }

  function audit(s) {
    const d = model(s);
    const rows = d.rows.filter(row => (!d.auditType || row.kind === d.auditType) && (!d.day || row.time.startsWith(d.day))
      && (!d.keyword || (row.who + ' ' + row.what).toLowerCase().includes(d.keyword.toLowerCase())));
    return title('安全审计', '默认保留 180 天。可按操作者、应用和事件日期查询。')
      + '<div class="card">' + field('事件类别','ar-kind',select('ar-kind', [['','全部'], ...['应用','配置','账号'].map(v => [v,v])],d.auditType))
      + field('操作者或应用','ar-search',textInput('ar-search',d.keyword))
      + field('事件日期','ar-day',`<input type="date" id="ar-day" value="${esc(d.day)}">`)
      + cardActions(control('筛选事件','filter','',true) + control('清除条件','clear-filter')) + '</div><section class="card"><h3>匹配事件 · ' + rows.length + '</h3>'
      + (rows.map(row => cardRow(row.what, row.time + ' · ' + row.who, badge(row.kind))).join('') || '<p>没有符合条件的记录。</p>') + '</section>';
  }

  function userPage(s) {
    const u = model(s).target, active = u.status === '正常';
    return title('用户管理', '处理开发者资格、账号状态和已提交的删除申请。') + '<section class="card">'
      + cardRow(u.name, u.status + ' · 稳定编号 member-014', badge(u.status))
      + (u.status === '已删除' ? '' : cardRow('开发者资格', s.targetDeveloper ? '已授予' : '尚未授予', control(s.targetDeveloper ? '撤回管理权' : '授予管理权', 'grant', '', false, !active))
        + cardRow('账号访问', active ? '登录和既有会话可用' : '已撤销既有访问', control(active ? '停用账号' : '恢复账号', active ? 'start-stop-user' : 'start-enable-user'))
        + cardRow('账号恢复', '核验用户后可发起受控重置，用户随后重新登录。', active ? navButton('核验账号恢复申请','account-recovery','admin') : badge('账号停用中'))
        + cardRow('账号删除申请', u.requested ? '已由用户提交 · 等待管理员处理' : '已处理', control('处理申请', 'start-delete-user')))
      + '</section>' + (u.ownsApp && u.status !== '已删除' ? '<section class="card">' + cardRow('目标账号拥有的应用', '数据导出 · 已有用户接入',
        control('移交给部署管理员', 'start-transfer')) + '</section>' : '');
  }

  function adminApps(s) {
    return title('应用管理','查看应用运行状态，处理影响全部使用者的凭据泄露。')
      + s.apps.map((a,i) => { const app = appAt(s,i);
        return '<section class="card">' + cardRow(a.name, clientId(i) + ' · ' + a.review.aud, badge(app.review.stage === 'active' ? '启用' : '停用')) + '</section>' + incidentCard(s,i);
      }).join('');
  }

  function scopeDirectory(s) {
    const enabled = model(s).reportScopeEnabled;
    return title('权限目录','应用只能请求已获准的权限。资源服务还会核对受众、资源归属和业务权限。')
      + '<section class="card"><h3>OIDC 权限</h3>'
      + cardRow('openid','以用户身份登录',badge('标准'))
      + cardRow('profile','获取已同意披露的基本资料',badge('标准'))
      + cardRow('email','获取已同意披露的联系邮箱',badge('标准')) + '</section>'
      + '<section class="card"><h3>业务权限</h3>' + cardRow('read:reports','只读访问统计报表 · ' + (enabled ? '已启用' : '已停用'),
        control(enabled ? '停用权限' : '重新启用', enabled ? 'start-stop-scope' : 'start-enable-scope')) + '</section>';
  }

  function integration(s) {
    const d = model(s), a = appAt(s,d.selected);
    if (!a) return developerApps(s);
    return title('接入指引',esc(a.name) + ' · 授权码与 S256 PKCE',control('应用详情','detail',d.selected))
      + '<section class="card"><h3>接入参数</h3>' + cardRow('Client ID',clientId(d.selected))
      + cardRow('Issuer（演示）','https://auth.example.invalid') + cardRow('回调地址',a.review.redirect)
      + cardRow('目标 API',a.review.aud) + cardRow('已登记权限',a.review.scopes.join(' ')) + '</section>'
      + '<section class="card"><h3>会话与续期</h3><p>' + (a.type === 'public'
        ? '浏览器可发起授权码登录。纯公开客户端不领取刷新令牌，授权到期后重新发起授权。'
        : '业务后端保管刷新令牌并协调续期。默认浏览器只持有会话 Cookie；浏览器直连资源 API 时，可由业务后端提供短期访问令牌。') + '</p></section>';
  }

  const actions = {
    rotate: ['轮转应用凭据','新值仅展示一次，旧值可在 24 小时重叠期内使用，已有令牌继续有效。'],
    incident: ['确认凭据已泄露','立即停用应用并永久作废泄露凭据，撤销该应用全部用户的访问令牌、刷新令牌和未兑换授权码。'],
    replace: ['生成替换凭据','新值仅本次展示。完成替换后，应用仍需单独恢复。'],
    resume: ['恢复应用接入','确认新凭据已经部署且事故已处理。使用者需要重新取得令牌。'],
    provider: ['保存上游配置','当前配置通过模拟检查后生效，替换的凭据无法回读。'],
    'stop-user': ['停用账号','结束该用户全部本地会话，撤销本地令牌和未兑换授权码。'],
    'enable-user': ['恢复账号','恢复后须重新登录，撤销的旧凭据继续失效。'],
    'stop-scope': ['停用 read:reports','停止为任何应用新发或续期取得该权限，并使包含此权限的存量访问令牌失效。'],
    'enable-scope': ['重新启用 read:reports','允许已登记的应用重新申请；先前失效的访问令牌保持失效。'],
    'delete-user': ['处理账号删除申请','先停用并撤销访问，移交应用后清理个人资料和身份绑定。审计按保留策略处理。'],
    transfer: ['移交应用所有权','将目标用户的应用「数据导出」移交给部署管理员。']
  };

  function confirmPanel(s) {
    const p = model(s).pending;
    return `<section class="card" id="ar-confirm" tabindex="-1"><h2>${esc(actions[p.op][0])}</h2><p>${esc(actions[p.op][1])}</p>
      ${p.index !== null ? cardRow('目标应用', s.apps[p.index]?.name || '未知') : ''}
      ${cardRow('重新认证', p.verified ? '管理员或开发者身份已模拟核验' : '需要近期重新认证', p.verified ? badge('已核验') : control('模拟重新认证','verify'))}
      ${cardActions(control('确认执行','commit','',true,!p.verified) + control('取消','cancel'))}</section>`;
  }

  function start(s, op, index = null) {
    if (!actions[op]) return;
    model(s).pending = { op, index, verified: false, page: s.page, area: s.area };
    render(); document.getElementById('ar-confirm')?.focus();
  }
  function finish(s) {
    const d = model(s), p = d.pending;
    if (!p?.verified || p.page !== s.page || p.area !== s.area) return;
    const a = p.index !== null ? appAt(s,p.index) : null, r = a?.review;
    d.pending = null;
    const user = d.target;
    const log = (kind, what) => record(s,kind,what);
    switch (p.op) {
      case 'rotate': case 'replace': {
        if (!r || a.type === 'public' || (p.op === 'rotate' ? r.stage !== 'active' || r.count >= 2 : r.stage !== 'disabled')) break;
        r.generation++; r.count = p.op === 'rotate' ? 2 : 1;
        if (p.index === 0) { s.secrets = r.count; s.secretGeneration = r.generation; }
        if (p.op === 'replace') r.stage = 'replaced';
        d.selected = p.index; d.shown = { index: p.index, generation: r.generation };
        if (s.area === 'developer') s.page = 'credentials';
        log('应用', `「${a.name}」已生成${p.op === 'rotate' ? '轮转' : '替换'}凭据`); break;
      }
      case 'incident':
        if (!r || r.stage !== 'active') break;
        r.stage = 'disabled'; r.count = 0; d.shown = null;
        if (p.index === 0) { s.secrets = 0; s.accessCount = 0; s.refreshCount = 0; s.codeCount = 0; s.authRequest = false; }
        log('应用', `「${a.name}」已停用，所有用户的旧令牌、授权码与应用凭据已作废`); break;
      case 'resume':
        if (!r || r.stage !== 'replaced') break;
        r.stage = 'active'; d.shown = null; log('应用', `「${a.name}」已恢复接入`); break;
      case 'provider': {
        const e = d.providerEditor;
        if (!e?.checked || e.mode === 'readonly') break;
        const provider = e.mode === 'new' ? { kind:'OIDC', issuer:e.issuer, version:0 } : d.providers[e.index];
        provider.name = e.name; provider.enabled = e.enabled;
        if (e.secret === 'replace' || e.mode === 'new') provider.version++;
        if (e.mode === 'new') d.providers.push(provider);
        d.providerEditor = null; s.providerUpdates++;
        log('配置', `已保存「${provider.name}」${e.secret === 'replace' ? '并替换凭据' : '，已有凭据保留'}`); break;
      }
      case 'stop-user': user.status = '已停用'; log('账号','已停用 member-014，并撤销其访问'); break;
      case 'enable-user': user.status = '正常'; log('账号','已恢复 member-014，须重新登录'); break;
      case 'stop-scope': d.reportScopeEnabled = false; log('配置','已停用 read:reports 并使含有该权限的既有访问令牌失效'); break;
      case 'enable-scope': d.reportScopeEnabled = true; log('配置','已重新启用 read:reports，原令牌保持失效'); break;
      case 'transfer': user.ownsApp = false; log('应用','已将「数据导出」移交给部署管理员'); break;
      case 'delete-user':
        if (!user.requested || user.status === '已删除') break;
        if (user.ownsApp) { user.status = '已停用'; log('账号','已停用 member-014 并撤销访问，请先移交应用再继续删除'); break; }
        user.status = '已删除'; user.requested = false; user.name = '已删除账号'; s.targetDeveloper = false;
        log('账号','已清理 member-014 的个人资料与身份绑定'); break;
    }
    render();
  }

  function page(s) {
    if (!['developer','admin'].includes(s.area)) { clearTransient(s); return null; }
    const d = model(s);
    const allowed = s.service === 'up' && (s.area === 'admin' ? AuthModel.admin(s) : AuthModel.developer(s));
    const k = s.area + '/' + s.page;
    if (!allowed) { clearTransient(s); return null; }
    if (d.lastView !== k) {
      d.pending = null;
      if (s.page !== 'providers') d.providerEditor = null;
      if (s.page !== 'credentials' && s.page !== 'admin-apps') d.shown = null;
    }
    d.lastView = k;
    if (d.pending) return confirmPanel(s);
    const views = s.area === 'developer'
      ? { apps:developerApps, create:x=>appForm(x,false), detail:x=>appForm(x,true), credentials:showCredential, integration }
      : { providers, settings, brand:brandPage, audit, users:userPage, scopes:scopeDirectory, 'admin-apps':adminApps };
    const body = views[s.page]?.(s);
    if (s.area === 'admin' && s.page === 'admin-apps' && d.shown) {
      return `<section class="card"><h3>新演示凭据</h3><code>DEMO-ONLY-CLIENT-${d.shown.index + 1}-V${d.shown.generation}</code>
        ${cardActions(control('已记录，关闭展示','hide-secret'))}</section>` + body;
    }
    return body ?? null;
  }
  function clearTransient(s) {
    const d = s.reviewOperations; if (!d) return;
    d.lastView = ''; d.pending = null; d.providerEditor = null; d.shown = null;
  }

  function handleClick(el) {
    const s = state, d = model(s), op = el.dataset.adminReview, ref = el.dataset.ref;
    if (s.service !== 'up' || !(s.area === 'admin' ? AuthModel.admin(s) : s.area === 'developer' && AuthModel.developer(s))) return;
    if (op === 'verify') { if (d.pending) d.pending.verified = true; render(); document.getElementById('ar-confirm')?.focus(); return; }
    if (op === 'cancel') { d.pending = null; render(); return; }
    if (op === 'commit') { finish(s); return; }
    if (d.pending) return;
    const shared = new Set(['start-incident','start-replace','start-resume','hide-secret']);
    const devOnly = new Set(['detail','credentials','save-app','create-app','expire','start-rotate']);
    if ((s.area === 'developer' && !shared.has(op) && !devOnly.has(op)) ||
        (s.area === 'admin' && devOnly.has(op))) return;
    if (op.startsWith('start-')) {
      const code = op.slice(6), appOp = ['rotate','incident','replace','resume'].includes(code);
      if (!appOp && s.area !== 'admin') return;
      start(s, code, appOp ? Number(ref === '' ? d.selected : ref) : null); return;
    }
    switch (op) {
      case 'detail': case 'credentials':
        if (s.area !== 'developer' || !appAt(s,Number(ref))) return;
        d.selected = Number(ref); d.shown = null; s.page = op; break;
      case 'save-app': case 'create-app': saveApp(s, op === 'save-app'); return;
      case 'hide-secret': d.shown = null; break;
      case 'expire': {
        const r = appAt(s,d.selected)?.review;
        if (r?.stage === 'active' && r.count === 2) {
          r.count = 1; if (d.selected === 0) s.secrets = 1;
          record(s,'应用','旧应用凭据的重叠期已结束');
        }
        break;
      }
      case 'provider-new': d.providerEditor = { mode:'new', name:'企业 A', issuer:oidcIssuers[1][0], secret:'replace', enabled:true }; break;
      case 'provider-read': d.providerEditor = { mode:'readonly' }; break;
      case 'provider-edit': {
        const p = d.providers[Number(ref)]; if (!p) return;
        d.providerEditor = { ...p, mode:'edit', index:Number(ref), secret:'keep' }; break;
      }
      case 'provider-back': d.providerEditor = null; break;
      case 'provider-test': if (!captureProvider(s)) return; break;
      case 'provider-save': if (captureProvider(s)) start(s,'provider'); return;
      case 'brand-open': s.page = 'brand'; break;
      case 'brand-save': {
        const name = val('ar-brand-name'), mark = val('ar-mark'), color = val('ar-color');
        if (!name || !Object.hasOwn(marks,mark) || !Object.hasOwn(palette,color)) { clearFormError('请填写名称并选择可用的标志和主题色。'); return; }
        d.brand = { name,mark,color }; record(s,'配置','已更新系统品牌'); break;
      }
      case 'filter': d.auditType = val('ar-kind'); d.keyword = val('ar-search'); d.day = val('ar-day'); break;
      case 'clear-filter': d.auditType = ''; d.keyword = ''; d.day = ''; break;
      case 'grant':
        if (d.target.status !== '正常') return;
        s.targetDeveloper = !s.targetDeveloper; record(s,'账号',s.targetDeveloper ? '已授予 member-014 开发者资格' : '已撤回 member-014 的应用管理权'); break;
      default: return;
    }
    render();
  }

  document.addEventListener('click', event => {
    const btn = event.target.closest('button');
    if (!btn) return;
    if ((btn.dataset.area && btn.dataset.area !== state.area) ||
        ['OUTAGE','LOGOUT','EXPIRE_SESSION','FIXTURE','RESET'].includes(btn.dataset.action)) clearTransient(state);
  }, true);
  document.addEventListener('click', event => {
    const el = event.target.closest('button[data-admin-review]');
    if (el && !el.disabled) handleClick(el);
  });
  return { page, leave: clearTransient, brand: s => s?.reviewOperations?.brand || baseBrand, reset: () => { if (state.reviewOperations) delete state.reviewOperations; } };
})();
