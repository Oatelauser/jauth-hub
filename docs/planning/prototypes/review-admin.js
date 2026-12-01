/* Interactive administration fixtures for the offline design review. */
window.reviewAdmin = (() => {
  const audiences = ['workspace-api', 'reports-api'];
  const palette = { '#304BD9': '钴蓝', '#126458':'青绿', '#2259AA': '深蓝', '#713D84': '梅紫' };
  const marks = { 'J': 'J 字标', '◆': '菱形', '●': '圆形', '▲': '三角形' };
  const baseBrand = { name: 'JAuth Hub', mark: 'J', color: '#304BD9' };
  const platformUrls = { GitHub:'https://github.com', Google:'https://accounts.google.com' };
  const oidcIssuers = [
    ['https://id.example.invalid', '公开演示身份提供方'],
    ['https://sso.corp.example.invalid', '企业 A · 部署方已放行，企业 CA 已配置'],
    ['https://unknown.corp.example.invalid', '企业 B · 内网地址未获部署方放行']
  ];

  // Provider registrations belong to the deployment and survive switching the preview identity.
  const registrations = [
    { id:'github', name:'GitHub', kind:'GitHub', issuer:platformUrls.GitHub, clientId:'demo-github-client', enabled:true, version:1 },
    { id:'xinghe-oidc', name:'星河身份目录', kind:'OIDC', issuer:oidcIssuers[0][0], clientId:'demo-xinghe-client', enabled:false, version:1 },
    { id:'system-a', name:'系统 A', kind:'OIDC', issuer:'https://identity.corp.example.invalid', clientId:'demo-system-a', enabled:true, version:1, readonly:true }
  ];
  let nextOidc = 1;
  const loginProviders = () => registrations.filter(p => p.enabled).map(({ id,name,kind }) => ({ id,name,kind }));
  const callbackUrl = id => 'https://auth.example.invalid/login/oauth2/code/' + id;

  function model(s) {
    if (!s.reviewOperations) {
      if (s.apps.length === 1 && ['云帆工作台','工作台演示应用'].includes(s.apps[0].name)) {
        Object.assign(s.apps[0], { name:'云帆工作台', purpose:'团队任务、日历与协作空间', symbol:'layers-3', tone:'indigo' });
        s.apps.push(
          { name:'星图报表', type:'public', purpose:'浏览器端经营分析与数据报表', symbol:'layout-dashboard', tone:'mint', host:'insights', audience:'reports-api' },
          { name:'映山发布台', type:'confidential', purpose:'团队发布流水线与版本跟踪', symbol:'terminal', tone:'amber', host:'releases', incident:true }
        );
        s.quota = 6;
      }
      const users = [
        { id:'member-014', name:'林小满', handle:'lin.xiaoman', status:'正常', ownsApp:true, requested:true, developer:true, mfa:true },
        { id:'member-021', name:'陈澄', handle:'chen.cheng', status:'正常', ownsApp:false, requested:false, developer:false, mfa:true },
        { id:'member-037', name:'安然', handle:'an.ran', status:'正常', ownsApp:false, requested:false, developer:true, mfa:false },
        { id:'member-042', name:'周行', handle:'zhou.xing', status:'已停用', ownsApp:false, requested:false, developer:false, mfa:true }
      ];
      s.reviewOperations = {
        selected: 0, brand: { ...baseBrand }, providerEditor: null,
        pending: null, shown: null, auditType: '', keyword: '', day: '', reportScopeEnabled: true,
        users, userIndex:0, filters:{ apps:{q:'',kind:''},users:{q:'',kind:''},providers:{q:'',kind:''} },
        exportOwner:'林小满', managedIndex:null,
        rows: [
          { time:'2026-12-01 10:32', kind:'应用', who:'云帆协作团队', what:'更新云帆工作台回调地址' },
          { time:'2026-12-01 09:46', kind:'应用', who:'部署管理员', what:'停用映山发布台并撤销旧凭据' },
          { time:'2026-12-01 09:18', kind:'配置', who:'部署管理员', what:'通过 GitHub 登录连接检查' },
          { time:'2026-11-30 16:35', kind:'账号', who:'林小满', what:'提交账号删除申请' },
          { time:'2026-11-30 14:07', kind:'配置', who:'部署管理员', what:'加载系统 A 部署配置' }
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
  const clientId = index => ['cli_9x4w7bf8','cli_k34rg6tj','cli_5ft82vsd'][index] || 'cli_workspace_' + (Number(index) + 1);
  const record = (s, kind, what) => {
    const d = model(s);
    d.rows.unshift({ time: '2026-12-01 ' + new Date().toTimeString().slice(0, 5), kind,
      who: s.area === 'admin' ? '部署管理员' : '云帆协作团队', what });
    s.notice = what;
  };

  function appAt(s, index) {
    const app = s.apps[index];
    if (app && !app.review) {
      app.review = { redirect: 'https://' + (app.host || 'workspace') + '.example.invalid/callback', aud: app.audience || audiences[0],
        scopes: ['openid', 'profile'], stage: app.incident ? 'disabled' : 'active', generation: 1, count: app.type === 'public' || app.incident ? 0 : 1 };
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
  const icon = (name, size = 18) => window.suiteIcon?.(name, size) || '';
  const pill = (label, tone = '') => `<span class="ops-pill ${tone && 'ops-' + tone}"><i aria-hidden="true"></i>${esc(label)}</span>`;
  const stagePill = r => r.stage === 'active' ? pill('运行中','positive') : pill(r.stage === 'replaced' ? '待恢复' : '已停用','warning');
  const appIcon = a => `<span aria-hidden="true" class="ops-app-icon ops-${a.tone || 'indigo'}">${icon(a.symbol || 'app-window',22)}</span>`;
  const head = (name, text, end = '') => `<header class="ops-head"><div><h1>${esc(name)}</h1><p>${esc(text)}</p></div>${end}</header>`;
  const actionLink = (label, op, ref = '') => `<button type="button" class="ops-link" data-admin-review="${esc(op)}" data-ref="${esc(ref)}">${esc(label)} ${icon('chevron-right',14)}</button>`;
  const primaryNav = (label, page, area) => `<button class="primary ops-add" data-action="NAV" data-area="${area}" data-page="${page}">${icon('plus',17)}${esc(label)}</button>`;
  const emptyList = () => '<div class="ops-empty"><strong>没有匹配的记录</strong><p>试试其他关键词或筛选条件。</p></div>';
  function filterBar(s, table, label, choices) {
    const value = model(s).filters[table];
    return `<form class="ops-filters" data-ops-filter="${table}">
      <label class="ops-search">${icon('search',17)}<input type="search" name="q" value="${esc(value.q)}" placeholder="${esc(label)}" aria-label="${esc(label)}"></label>
      <label class="ops-select"><span class="ops-sr">筛选条件</span><select name="kind">${choices.map(([k,v]) => `<option value="${esc(k)}"${value.kind === k ? ' selected' : ''}>${esc(v)}</option>`).join('')}</select></label>
      <button type="submit" class="ops-query">筛选</button>${(value.q || value.kind) ? control('清除','reset-filter',table) : ''}</form>`;
  }
  function panelHeader(label, counter, action = '') {
    return `<header class="ops-panel-head"><div><h3>${esc(label)}</h3>${counter === null ? '' : `<span class="ops-count">${esc(counter)}</span>`}</div>${action}</header>`;
  }
  const includesTerm = (q, values) => values.join(' ').toLocaleLowerCase().includes(q.toLocaleLowerCase());
  const appType = a => a.type === 'public' ? '公开客户端' : '机密客户端';
  const tabPages = [['detail','概览'],['configuration','回调与权限'],['credentials','凭据'],['integration','接入配置']];
  function appHeader(s) {
    const d = model(s), a = appAt(s,d.selected);
    if (!a) return '';
    return `<div class="ops-back">${navButton('所有应用','apps','developer')}</div><header class="ops-object">${appIcon(a)}<div><h1>${esc(a.name)}</h1><p>${esc(a.purpose || appType(a))}</p></div>${stagePill(a.review)}</header><nav class="ops-tabs" aria-label="应用详情">${tabPages.map(([p,name]) =>
      `<button data-admin-review="app-tab" data-ref="${p}" ${s.page === p ? 'aria-current="page"' : ''}>${name}</button>`).join('')}</nav>`;
  }
  function appOverview(s) {
    const d = model(s), a = appAt(s,d.selected); if (!a) return developerApps(s);
    return `<div class="ops-detail-grid"><section class="ops-panel">${panelHeader('应用资料',null,actionLink('编辑资料','app-tab','configuration'))}
      <dl class="ops-props"><dt>Client ID</dt><dd><code>${clientId(d.selected)}</code> ${actionLink('复制','copy','id')}</dd>
      <dt>客户端类型</dt><dd>${appType(a)}</dd><dt>发布团队</dt><dd>云帆协作团队</dd><dt>用途</dt><dd>${esc(a.purpose || '业务系统接入')}</dd></dl></section>
      <section class="ops-panel">${panelHeader('授权配置',null,actionLink('编辑配置','app-tab','configuration'))}
      <dl class="ops-props"><dt>目标 API</dt><dd><code>${esc(a.review.aud)}</code></dd><dt>回调地址</dt><dd><code>${esc(a.review.redirect)}</code></dd>
      <dt>权限</dt><dd>${a.review.scopes.map(scope => `<code class="ops-scope">${esc(scope)}</code>`).join(' ')}</dd></dl></section></div>`;
  }
  function developerApps(s) {
    const f = model(s).filters.apps;
    const rows = s.apps.map((_, i) => [i,appAt(s,i)]).filter(([i,a]) => (!f.kind || f.kind === a.type || (f.kind === 'disabled' && a.review.stage !== 'active'))
      && includesTerm(f.q,[a.name, a.purpose, a.review.aud,clientId(i)]));
    return head('应用工作台','管理你拥有的 OAuth 应用及其授权配置。',primaryNav('创建应用','create','developer'))
      + `<section class="ops-panel">${panelHeader('已接入应用',s.apps.length,`<span class="ops-cap">配额 ${s.apps.length} / ${s.quota}</span>`)}
      ${filterBar(s,'apps','搜索应用名称、Client ID 或受众',[['','全部类型与状态'],['confidential','机密客户端'],['public','公开客户端'],['disabled','已停用']])}
      ${rows.length ? `<div class="ops-grid ops-app-grid ops-cols" aria-hidden="true"><span>应用 / 用途</span><span>客户端类型</span><span>资源受众</span><span>状态</span><span></span></div>` + rows.map(([i,a]) =>
        `<div class="ops-grid ops-app-grid ops-record"><div class="ops-object-name">${appIcon(a)}<div><button class="ops-name" data-admin-review="detail" data-ref="${i}">${esc(a.name)}</button><small>${esc(a.purpose || '业务系统接入')}</small></div></div>
        <span class="ops-cell" data-title="客户端类型">${appType(a)}</span><span class="ops-cell" data-title="资源受众"><code>${esc(a.review.aud)}</code></span>
        <span class="ops-cell" data-title="状态">${stagePill(a.review)}</span><span class="ops-row-end">${actionLink('管理','detail',i)}</span></div>`).join('') : emptyList()}</section>`;
  }

  function appForm(s, editing) {
    const d = model(s), a = editing && appAt(s, d.selected);
    if (editing && !a) return developerApps(s);
    const r = a?.review;
    return (editing ? '' : head('创建应用','登记新客户端的身份、受众和授权范围。',navButton('返回应用列表','apps','developer')))
      + `<div class="ops-form card"><h3>${editing ? '应用配置' : '应用资料'}</h3>${field('应用名称', 'ar-name', textInput('ar-name', a?.name || '', 48))}
        ${field('应用用途', 'ar-purpose',textInput('ar-purpose',a?.purpose || '',96))}
        ${editing ? cardRow('客户端类型', a.type === 'public' ? '公开客户端 · S256 PKCE' : '机密客户端 · S256 PKCE')
          : field('客户端类型', 'ar-type', select('ar-type', [['confidential', '机密客户端 · 有业务后端'], ['public', '公开客户端 · 浏览器应用']], 'confidential'))}
        ${field('精确回调地址', 'ar-callback', textInput('ar-callback', r?.redirect || 'https://workspace.example.invalid/callback', 240))}
        <small>使用完整 HTTPS 地址。浏览器授权请求须与登记值精确匹配。</small>
        ${field('目标 API（单一受众）', 'ar-aud', select('ar-aud', audiences.map(v => [v, v]), r?.aud || audiences[0]))}
        <fieldset><legend>申请权限</legend>${['openid','profile','email'].map(v => `<label class="check"><input type="checkbox" id="ar-scope-${v}" ${(r?.scopes || ['openid']).includes(v) ? 'checked' : ''} ${v === 'openid' ? 'disabled' : ''}><span>${v}</span></label>`).join('')}</fieldset>
        ${feedback}${cardActions(control(editing ? '保存应用信息' : '创建应用', editing ? 'save-app' : 'create-app', '', true)
          + navButton('返回应用列表', 'apps', 'developer'))}</div>`;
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
    a.name = name; a.purpose = val('ar-purpose') || '业务系统接入';
    Object.assign(a.review, { redirect, aud, scopes: ['openid', ...['profile','email'].filter(v => checkbox('ar-scope-' + v))] });
    record(s, '应用', `${editing ? '已更新' : '已登记'}应用「${name}」`);
    if (!editing && a.type === 'confidential') {
      if (d.selected === 0) { s.secrets = 1; s.secretGeneration = 1; }
      d.shown = { index: d.selected, generation: 1 };
    }
    s.page = !editing && a.type === 'confidential' ? 'credentials' : 'detail';
    render();
  }

  function showCredential(s) {
    const d = model(s), a = appAt(s, d.selected);
    if (!a) return developerApps(s);
    const r = a.review;
    let html = '';
    if (a.type === 'public') return html + '<div class="card"><h3>公开客户端</h3><p>本应用使用授权码和 S256 PKCE，无需应用密钥。</p></div>';
    if (d.shown?.index === d.selected) html += `<section class="card"><h3>新凭据仅显示一次</h3><p>关闭后只显示凭据状态。</p>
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
    const all = registrations, f = d.filters.providers;
    const matching = all.filter(p => includesTerm(f.q,[p.name,p.issuer,p.kind]) && (!f.kind || f.kind === (p.readonly ? 'deployed' : 'managed') || (f.kind === 'off' && !p.enabled)));
    return head('登录提供方','管理第三方和企业身份来源。','<div class="ops-provider-actions"><button type="button" data-provider-preview>预览登录页</button>'+control('添加登录方式','provider-new','',true)+'</div>')
      + `<section class="ops-panel">${panelHeader('身份来源',all.length)}${filterBar(s,'providers','搜索名称或 Issuer',[['','全部来源'],['managed','网页维护'],['deployed','部署维护'],['off','已停用']])}
      ${matching.map(p => `<div class="ops-provider"><div class="ops-object-name"><span class="ops-app-icon ${p.readonly ? 'ops-mint' : 'ops-slate'}">${icon(p.kind === 'OIDC' ? 'network' : 'globe',19)}</span><div><strong>${esc(p.name)}</strong><small>${esc(p.issuer)}</small></div></div>
      <span class="ops-cell" data-title="配置来源">${p.readonly ? '部署维护 · 只读' : '网页维护'}</span>${pill(p.enabled ? '已启用' : '已停用',p.enabled ? 'positive' : 'quiet')}
      ${actionLink(p.readonly ? '查看配置' : '编辑配置',p.readonly ? 'provider-read' : 'provider-edit',p.id)}</div>`).join('') || emptyList()}</section>`;
  }
  function newProvider(kind) {
    return { mode:'new', kind, id:kind === 'OIDC' ? 'oidc-' + nextOidc : kind.toLowerCase(),
      name:kind === 'OIDC' ? '企业 A' : kind, issuer:platformUrls[kind] || oidcIssuers[1][0],
      clientId:'', secret:'replace', supplied:false, enabled:true };
  }

  function providerEditor(s) {
    const e = model(s).providerEditor;
    const source = e.kind === 'GitHub' ? '平台地址' : 'Issuer';
    if (e.mode === 'readonly') return head(e.name + '登录配置', '由部署方维护') + '<div class="card">'
      + cardRow(source,e.issuer) + cardRow('Client ID',e.clientId) + cardRow('回调地址',callbackUrl(e.id))
      + cardRow('凭据来源','外部密钥引用 · 已配置',badge('只读'))
      + cardActions(control('返回提供方列表','provider-back')) + '</div>';
    const choosing = e.mode === 'new';
    const kinds = ['Google','GitHub','OIDC'].map(kind => {
      const unavailable = kind !== 'OIDC' && registrations.some(p => p.kind === kind);
      const label = kind === 'OIDC' ? '可信 OIDC' : kind;
      return `<option value="${kind}"${e.kind === kind ? ' selected' : ''}${unavailable ? ' disabled' : ''}>${label}${unavailable ? '（已配置）' : ''}</option>`;
    }).join('');
    const typeField = choosing ? field('提供方类型','ar-provider-kind','<select id="ar-provider-kind">'+kinds+'</select>') : cardRow('提供方类型',e.kind);
    const issuerField = choosing && e.kind === 'OIDC' ? field(source,'ar-issuer',select('ar-issuer',oidcIssuers,e.issuer)) : cardRow(source,e.issuer);
    const hint = e.supplied ? '已接收演示凭据。可留空继续。' : choosing ? '仅使用虚构的演示凭据。' : '已有凭据已配置，留空保留。';
    return head(choosing ? '添加登录方式' : '编辑登录方式','配置上游应用后，用户可以在登录页选择已启用的方式。')
      + `<section class="card">${typeField}
      ${field('登录按钮名称','ar-provider-name',textInput('ar-provider-name',e.name,48))}${issuerField}
      ${cardRow('登记到上游的回调地址',callbackUrl(e.id))}
      ${field('Client ID','ar-client-id',textInput('ar-client-id',e.clientId,240))}
      ${field('Client Secret','ar-provider-secret','<input type="password" id="ar-provider-secret" autocomplete="off" placeholder="'+hint+'">')}
      <div class="ops-provider-hint"><small>${hint}</small> ${control('使用示例参数','provider-demo')}</div>
      <label class="check"><input type="checkbox" id="ar-enabled" ${e.enabled ? 'checked' : ''}><span>在登录页启用此方式</span></label>
      ${e.kind === 'OIDC' ? '<small>企业内网地址需要部署方预先放行，并配置受信任的 CA。</small>' : ''}
      ${e.checked ? note('演示参数检查已通过。') : ''}${feedback}
      ${cardActions(control('检查演示参数','provider-test') + control('审核并保存','provider-save','',true) + control('取消','provider-back'))}</section>`;
  }

  function captureProvider(s) {
    const e = model(s).providerEditor;
    if (!e || e.mode === 'readonly') return false;
    e.name = val('ar-provider-name'); e.clientId = val('ar-client-id'); e.enabled = checkbox('ar-enabled');
    if (e.mode === 'new' && e.kind === 'OIDC') e.issuer = val('ar-issuer');
    const secret = document.getElementById('ar-provider-secret');
    if (secret.value) { e.supplied = true; secret.value = ''; }
    e.secret = e.supplied ? 'replace' : 'keep';
    e.checked = false;
    if (!e.name || !e.clientId || (e.mode === 'new' && !e.supplied)) {
      clearFormError('请填写登录按钮名称、Client ID 和所需凭据。也可使用示例参数。'); return false;
    }
    if (e.kind === 'OIDC' && e.mode === 'new' && !oidcIssuers.slice(0,2).some(([u]) => u === e.issuer)) {
      clearFormError('内网地址未获部署方放行，现行配置仍有效。'); return false;
    }
    if (registrations.some(p => (e.mode === 'new' || p.id !== e.id) && (p.issuer === e.issuer || p.name.toLowerCase() === e.name.toLowerCase()))) {
      clearFormError('该来源或按钮名称已登记，请返回列表编辑现有配置或更换名称。'); return false;
    }
    e.checked = true;
    return true;
  }

  function settings(s) {
    const toggles = [['localSignup','允许本地自助注册'],['externalSignup','允许第三方首次开户'],['devOpen','允许正常用户创建应用']];
    return head('注册与部署策略', '本地注册和第三方首次开户分别生效。') + '<section class="card"><h3>账号准入</h3>'
      + toggles.map(([key,label]) => `<label class="check"><input type="checkbox" data-admin-setting="${key}" ${s[key] ? 'checked' : ''}><span>${label}</span></label>`).join('')
      + field('邮件策略', 'ar-mail', '<select id="ar-mail" data-admin-setting="mailPolicy"><option value="required"' + (s.mailPolicy === 'required' ? ' selected' : '') + '>要求验证邮箱</option><option value="none"' + (s.mailPolicy === 'none' ? ' selected' : '') + '>内网无邮件</option></select>')
      + '</section><section class="card">' + cardRow('品牌外观', model(s).brand.name + ' · 简体中文', control('编辑品牌', 'brand-open')) + '</section>';
  }

  function brandPage(s) {
    const b = model(s).brand;
    return head('品牌外观', '系统名称、标志和主题色显示在统一认证入口。')
      + `<div class="card">${field('系统名称','ar-brand-name',textInput('ar-brand-name', b.name, 32))}
        ${field('系统标志','ar-mark', select('ar-mark', Object.entries(marks), b.mark))}
        ${field('主题色','ar-color', select('ar-color', Object.entries(palette), b.color))}
        ${feedback}${cardActions(control('保存并预览','brand-save','',true) + navButton('返回策略','settings','admin'))}</div>
        <section class="card"><h3>当前品牌</h3><p style="color:${b.color}"><strong>${esc(b.mark)}　${esc(b.name)}</strong></p></section>`;
  }

  function audit(s) {
    const d = model(s);
    const rows = d.rows.filter(row => (!d.auditType || row.kind === d.auditType) && (!d.day || row.time.startsWith(d.day))
      && (!d.keyword || (row.who + ' ' + row.what).toLowerCase().includes(d.keyword.toLowerCase())));
    return head('安全审计', '默认保留 180 天。可按操作者、应用和事件日期查询。')
      + '<div class="card">' + field('事件类别','ar-kind',select('ar-kind', [['','全部'], ...['应用','配置','账号'].map(v => [v,v])],d.auditType))
      + field('操作者或应用','ar-search',textInput('ar-search',d.keyword))
      + field('事件日期','ar-day',`<input type="date" id="ar-day" value="${esc(d.day)}">`)
      + cardActions(control('筛选事件','filter','',true) + control('清除条件','clear-filter')) + '</div><section class="card"><h3>匹配事件 · ' + rows.length + '</h3>'
      + (rows.map(row => cardRow(row.what, row.time + ' · ' + row.who, badge(row.kind))).join('') || '<p>没有符合条件的记录。</p>') + '</section>';
  }

  function userPage(s) {
    const d = model(s), f = d.filters.users;
    const items = d.users.map((u,i) => [u,i]).filter(([u]) => includesTerm(f.q,[u.name,u.id,u.handle]) && (!f.kind || f.kind === u.status || (f.kind === '待删除' && u.requested)));
    return head('用户管理','查看账号状态、开发者资格和待处理申请。')
      + `<section class="ops-panel">${panelHeader('用户目录',d.users.length)}${filterBar(s,'users','搜索姓名、用户名或用户编号',[['','全部状态'],['正常','正常'],['已停用','已停用'],['待删除','有删除申请'],['已删除','已删除']])}
      <div class="ops-grid ops-user-grid ops-cols" aria-hidden="true"><span>用户</span><span>角色</span><span>账号状态</span><span>二次验证</span><span></span></div>${items.map(([u,i]) =>
        `<div class="ops-grid ops-user-grid ops-record"><div class="ops-object-name"><span class="ops-avatar ops-avatar-${i % 4}">${esc(u.name.slice(-1))}</span><div><button class="ops-name" data-admin-review="select-user" data-ref="${i}">${esc(u.name)}</button><small>${esc(u.handle || u.id)}</small></div></div>
        <span class="ops-cell" data-title="角色">${u.developer ? '开发者' : '成员'}</span><span class="ops-cell" data-title="状态">${pill(u.status,u.status === '正常' ? 'positive' : 'quiet')}</span><span class="ops-cell" data-title="二次验证">${u.status === '已删除' ? '—' : u.mfa ? '已启用' : '未设置'}</span>${actionLink('详情','select-user',i)}</div>`).join('') || emptyList()}</section>`;
  }
  function userDetail(s) {
    const d = model(s), u = d.users[d.userIndex], active = u.status === '正常';
    return `<div class="ops-back">${navButton('全部用户','users','admin')}</div>` + head(u.name,u.id,pill(u.status,active ? 'positive' : 'quiet')) + '<section class="card"><h3>账号与安全</h3>'
      + cardRow('用户名',u.handle || '个人资料已清理')
      + (u.status === '已删除' ? '' : cardRow('开发者资格', u.developer ? '已授予' : '尚未授予', control(u.developer ? '撤回管理权' : '授予管理权', 'grant', '', false, !active))
        + cardRow('账号访问', active ? '登录和既有会话可用' : '已撤销既有访问', control(active ? '停用账号' : '恢复账号', active ? 'start-stop-user' : 'start-enable-user'))
        + cardRow('账号恢复', '核验用户后可发起受控重置，用户随后重新登录。', active ? navButton('核验账号恢复申请','account-recovery','admin') : badge('账号停用中'))
        + cardRow('账号删除申请', u.requested ? '已由用户提交 · 等待管理员处理' : '没有待处理申请', u.requested ? control('处理删除申请','start-delete-user') : ''))
      + '</section>' + (u.ownsApp && u.status !== '已删除' ? '<section class="card">' + cardRow('目标账号拥有的应用', '数据导出 · 已有用户接入',
        control('移交给部署管理员', 'start-transfer')) + '</section>' : '');
  }

  function adminApps(s) {
    const d = model(s);
    if (d.managedIndex !== null) {
      const i = d.managedIndex, app = appAt(s,i);
      if (app) return '<div class="ops-back">' + actionLink('所有接入应用','managed-back') + '</div>'
        + head(app.name, clientId(i) + ' · ' + app.review.aud,stagePill(app.review))
        + '<section class="card">' + cardRow('所有者','云帆协作团队') + cardRow('客户端类型',appType(app)) + '</section>' + incidentCard(s,i);
    }
    return head('接入应用','查看运行状态，处理凭据泄露和应用归属。')
      + '<section class="ops-panel">' + panelHeader('应用目录',s.apps.length + 1)
      + s.apps.map((_,i) => { const app = appAt(s,i);
        return `<div class="ops-feed"><span class="ops-mini">${icon(app.symbol || 'app-window',17)}</span><div><strong>${esc(app.name)}</strong><small>云帆协作团队 · ${esc(app.review.aud)}</small></div>${stagePill(app.review)} ${actionLink('管理','manage-incident',i)}</div>`;
      }).join('') + `<div class="ops-feed"><span class="ops-mini">${icon('database',17)}</span><div><strong>数据导出</strong><small>所有者 · ${esc(d.exportOwner)}</small></div>${pill('运行中','positive')}${d.users[0].ownsApp ? actionLink('查看所有者','select-user',0) : ''}</div></section>`;
  }

  function adminOverview(s) {
    const d = model(s), prov = registrations, active = prov.filter(p => p.enabled).length;
    const requests = d.users.flatMap((u,i) => u.requested ? [{ user:u,index:i }] : []);
    const incidents = s.apps.map((_,i) => appAt(s,i)).filter(a => a.review.stage !== 'active');
    const pending = requests.length + incidents.length;
    const shortcut = (iconName,n,label,page) => `<button class="ops-stat" data-action="NAV" data-page="${page}" data-area="admin"><span class="ops-stat-icon">${icon(iconName,19)}</span><span><small>${label}</small><strong>${n}</strong></span>${icon('chevron-right',14)}</button>`;
    return head('管理概览','查看认证系统当前的待办、身份来源与近期安全事件。')
      + `<div class="ops-metrics">${shortcut('users',d.users.filter(u => u.status !== '已删除').length,'注册用户','users')}${shortcut('app-window',s.apps.length + 1,'接入应用','admin-apps')}${shortcut('network',active + ' / ' + prov.length,'启用的身份来源','providers')}</div>
      <div class="ops-dashboard"><section class="ops-panel">${panelHeader('待处理',pending)}
        ${requests.map(({user,index}) => `<div class="ops-task"><span class="ops-task-icon">${icon('user',20)}</span><div><strong>账号删除申请</strong><small>${esc(user.name)} · ${esc(user.id)}</small></div>${actionLink('处理申请','select-user',index)}</div>`).join('')}
        ${incidents.map(a => `<div class="ops-task"><span class="ops-task-icon">${icon('shield-alert',18)}</span><div><strong>应用凭据待处置</strong><small>${esc(a.name)}</small></div>${actionLink('处置凭据','manage-incident',s.apps.indexOf(a))}</div>`).join('')}
        ${pending ? '' : '<div class="ops-empty"><strong>待办已处理完毕</strong></div>'}</section>
      <section class="ops-panel">${panelHeader('身份来源',null,navButton('全部来源','providers','admin'))}
        ${prov.map(p => `<div class="ops-feed"><span class="ops-mini">${icon('globe',16)}</span><div><strong>${esc(p.name)}</strong><small>${p.readonly ? '部署维护' : '网页维护'}</small></div>${pill(p.enabled?'启用':'停用',p.enabled?'positive':'quiet')}</div>`).join('')}</section></div>
      <section class="ops-panel">${panelHeader('最近安全事件',null,navButton('查看审计','audit','admin'))}
      ${d.rows.slice(0,4).map(row => `<div class="ops-feed ops-audit-feed"><span class="ops-mini">${icon('activity',16)}</span><div><strong>${esc(row.what)}</strong><small>${esc(row.who)} · ${esc(row.kind)}</small></div><time>${esc(row.time)}</time></div>`).join('')}</section>`;
  }

  function scopeDirectory(s) {
    const enabled = model(s).reportScopeEnabled;
    return head('权限目录','应用只能请求已获准的权限。资源服务还会核对受众、资源归属和业务权限。')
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
    return '<section class="card"><h3>接入参数</h3>' + cardRow('Client ID',clientId(d.selected),actionLink('复制','copy','id'))
      + cardRow('Issuer','https://auth.example.invalid',actionLink('复制','copy','issuer')) + cardRow('回调地址',a.review.redirect,actionLink('复制','copy','redirect'))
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
    provider: ['保存上游配置','确认后登录页将按启用状态更新。替换的凭据仅供认证后端使用。'],
    'stop-user': ['停用账号','结束该用户全部本地会话，撤销本地令牌和未兑换授权码。'],
    'enable-user': ['恢复账号','恢复后须重新登录，撤销的旧凭据继续失效。'],
    'stop-scope': ['停用 read:reports','停止为任何应用新发或续期取得该权限，并使包含此权限的存量访问令牌失效。'],
    'enable-scope': ['重新启用 read:reports','允许已登记的应用重新申请；先前失效的访问令牌保持失效。'],
    'delete-user': ['处理账号删除申请','先停用并撤销访问，移交应用后清理个人资料和身份绑定。审计按保留策略处理。'],
    transfer: ['移交应用所有权','将目标用户的应用「数据导出」移交给部署管理员。']
  };

  function confirmPanel(s) {
    const p = model(s).pending;
    return `<section class="card" id="ar-confirm" tabindex="-1"><h1>${esc(actions[p.op][0])}</h1><p>${esc(actions[p.op][1])}</p>
      ${p.index !== null ? cardRow('目标应用', s.apps[p.index]?.name || '未知') : ''}
      ${p.op === 'provider' && model(s).providerEditor ? cardRow('登录入口',model(s).providerEditor.name, badge(model(s).providerEditor.enabled ? '启用' : '停用')) : ''}
      ${p.userId ? cardRow('目标账号',model(s).users.find(u=>u.id === p.userId)?.name || p.userId) : ''}
      ${cardRow('重新认证', p.verified ? '当前身份已核验' : '需要近期重新认证', p.verified ? badge('已核验') : control('重新认证','verify'))}
      ${cardActions(control('确认执行','commit','',true,!p.verified) + control('取消','cancel'))}</section>`;
  }

  function start(s, op, index = null) {
    if (!actions[op]) return;
    const d = model(s);
    d.pending = { op, index, userId:s.page === 'user-detail' ? d.users[d.userIndex].id : null, verified:false, page:s.page, area:s.area };
    render(); document.getElementById('ar-confirm')?.focus();
  }
  function finish(s) {
    const d = model(s), p = d.pending;
    if (!p?.verified || p.page !== s.page || p.area !== s.area) return;
    const a = p.index !== null ? appAt(s,p.index) : null, r = a?.review;
    d.pending = null;
    const user = d.users[d.userIndex];
    if (p.userId && user.id !== p.userId) return;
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
        const provider = e.mode === 'new' ? { id:e.id, kind:e.kind, issuer:e.issuer, version:0 } : registrations.find(p => p.id === e.id);
        if (!provider || provider.readonly) break;
        Object.assign(provider,{name:e.name,clientId:e.clientId,enabled:e.enabled});
        if (e.supplied) provider.version++;
        if (e.mode === 'new') {
          registrations.push(provider);
          if (e.kind === 'OIDC') nextOidc++;
        }
        d.providerEditor = null; s.providerUpdates++;
        log('配置', `已保存「${provider.name}」${e.secret === 'replace' ? '并替换凭据' : '，已有凭据保留'}`); break;
      }
      case 'stop-user': user.status = '已停用'; log('账号',`已停用 ${user.name} 并撤销其访问`); break;
      case 'enable-user': user.status = '正常'; log('账号',`已恢复 ${user.name}，须重新登录`); break;
      case 'stop-scope': d.reportScopeEnabled = false; log('配置','已停用 read:reports 并使含有该权限的既有访问令牌失效'); break;
      case 'enable-scope': d.reportScopeEnabled = true; log('配置','已重新启用 read:reports，原令牌保持失效'); break;
      case 'transfer': user.ownsApp = false; d.exportOwner = '部署管理员'; log('应用','已将「数据导出」移交给部署管理员'); break;
      case 'delete-user':
        if (!user.requested || user.status === '已删除') break;
        if (user.ownsApp) { user.status = '已停用'; log('账号',`已停用 ${user.id} 并撤销访问，请先移交应用再继续删除`); break; }
        user.status = '已删除'; user.requested = false; user.name = '已删除账号'; user.handle=''; user.developer = false;
        log('账号',`已清理 ${user.id} 的个人资料与身份绑定`); break;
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
      if (s.page !== 'admin-apps') d.managedIndex = null;
      if (s.page !== 'providers') d.providerEditor = null;
      if (s.page !== 'credentials' && s.page !== 'admin-apps') d.shown = null;
    }
    d.lastView = k;
    if (d.pending) return '<div class="ops-workspace">' + confirmPanel(s) + '</div>';
    const views = s.area === 'developer'
      ? { apps:developerApps, create:x=>appForm(x,false), detail:appOverview, configuration:x=>appForm(x,true), credentials:showCredential, integration }
      : { overview:adminOverview, providers, settings, brand:brandPage, audit, users:userPage, 'user-detail':userDetail, scopes:scopeDirectory, 'admin-apps':adminApps };
    const body = views[s.page]?.(s);
    if (s.area === 'admin' && s.page === 'admin-apps' && d.shown) {
      return '<div class="ops-workspace">' + body + `<section class="card"><h3>新凭据仅显示一次</h3><code>DEMO-ONLY-CLIENT-${d.shown.index + 1}-V${d.shown.generation}</code>
        ${cardActions(control('已记录，关闭展示','hide-secret'))}</section></div>`;
    }
    if (body == null) return null;
    const productHeader = s.area === 'developer' && tabPages.some(([p])=>p === s.page) && s.apps.length ? appHeader(s) : '';
    return '<div class="ops-workspace">' + productHeader + body + '</div>';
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
    const shared = new Set(['start-incident','start-replace','start-resume','hide-secret','reset-filter']);
    const devOnly = new Set(['detail','credentials','save-app','create-app','expire','start-rotate','app-tab','copy']);
    if ((s.area === 'developer' && !shared.has(op) && !devOnly.has(op)) ||
        (s.area === 'admin' && devOnly.has(op))) return;
    if (op.startsWith('start-')) {
      const code = op.slice(6), appOp = ['rotate','incident','replace','resume'].includes(code);
      if (!appOp && s.area !== 'admin') return;
      start(s, code, appOp ? Number(ref === '' ? d.selected : ref) : null); return;
    }
    switch (op) {
      case 'reset-filter':
        if (!Object.hasOwn(d.filters,ref)) return;
        d.filters[ref] = { q:'',kind:'' }; break;
      case 'select-user':
        if (s.area !== 'admin' || !d.users[Number(ref)]) return;
        d.userIndex = Number(ref); s.page='user-detail'; break;
      case 'manage-incident':
        if (s.area !== 'admin' || !appAt(s,Number(ref))) return;
        d.managedIndex=Number(ref); s.page='admin-apps'; break;
      case 'managed-back': d.shown=null; d.managedIndex=null; break;
      case 'app-tab':
        if (!tabPages.some(([p])=>p===ref)) return;
        if (ref !== s.page) d.shown = null;
        s.page=ref; break;
      case 'copy': {
        const client = appAt(s,d.selected); if (!client) return;
        const value = {id:clientId(d.selected),issuer:'https://auth.example.invalid',redirect:client.review.redirect}[ref]; if (!value) return;
        copyValue(el,value); return;
      }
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
      case 'provider-new': {
        const kind = ['Google','GitHub'].find(k => !registrations.some(p => p.kind === k)) || 'OIDC';
        d.providerEditor = newProvider(kind); break;
      }
      case 'provider-read': case 'provider-edit': {
        const p = registrations.find(item => item.id === ref);
        if (!p || p.readonly && op !== 'provider-read' || !p.readonly && op !== 'provider-edit') return;
        d.providerEditor = { ...p, mode:p.readonly ? 'readonly' : 'edit', secret:'keep', supplied:false }; break;
      }
      case 'provider-demo': {
        const e = d.providerEditor;
        if (!e || e.readonly) return;
        const client = document.getElementById('ar-client-id'), secret = document.getElementById('ar-provider-secret');
        if (client && secret) { if (!client.value) client.value='demo-' + e.id + '-client'; secret.value='demo-only-not-a-credential'; }
        return;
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
        if (d.users[d.userIndex].status !== '正常') return;
        d.users[d.userIndex].developer = !d.users[d.userIndex].developer;
        record(s,'账号',`${d.users[d.userIndex].developer ? '已授予' : '已撤回'} ${d.users[d.userIndex].name} 的应用管理权`); break;
      default: return;
    }
    render();
  }

  async function copyValue(el,value) {
    try {
      if (!navigator.clipboard) throw Error();
      await navigator.clipboard.writeText(value); el.textContent='已复制';
    } catch {
      const input=document.createElement('input'); input.value=value; input.readOnly=true; input.className='ops-copy-value';
      input.setAttribute('aria-label','选中后复制'); el.after(input); input.focus(); input.select();
      try { if (document.execCommand('copy')) { input.remove(); el.textContent='已复制'; el.focus(); } }
      catch { /* Leave the value selected for a keyboard copy. */ }
    }
  }
  document.addEventListener('change',event=>{
    if (event.target.id !== 'ar-provider-kind' || state.area !== 'admin' || state.page !== 'providers' || !AuthModel.admin(state)) return;
    const d=model(state), kind=event.target.value;
    if (d.providerEditor?.mode !== 'new' || !['Google','GitHub','OIDC'].includes(kind)) return;
    if (kind !== 'OIDC' && registrations.some(p => p.kind === kind)) return;
    d.providerEditor = newProvider(kind); render(); document.getElementById('ar-provider-kind')?.focus();
  });
  document.addEventListener('submit',event=>{
    const form=event.target.closest('form[data-ops-filter]'); if (!form) return;
    event.preventDefault();
    if (state.service !== 'up' || !(state.area === 'admin' ? AuthModel.admin(state) : AuthModel.developer(state))) return;
    const key=form.dataset.opsFilter, d=model(state);
    if (!Object.hasOwn(d.filters,key) || state.page !== key) return;
    d.filters[key]={ q:form.elements.q.value.trim(),kind:form.elements.kind.value }; render();
    document.querySelector('form[data-ops-filter] input')?.focus();
  });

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
  return { page, loginProviders, leave: clearTransient, brand: s => s?.reviewOperations?.brand || baseBrand, reset: () => { if (state.reviewOperations) delete state.reviewOperations; } };
})();
