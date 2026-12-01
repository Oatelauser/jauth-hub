/* The offline preview uses the product's navigation. Preview identities live in a separate dialog. */
(() => {
  const icon = window.suiteIcon;
  const panel = $("review-panel");
  const listMode = $("review-list-state");
  const originalPage = pageBody;
  const workspaces = {
    account: {label:"账号中心", kind:"个人工作区", icon:"circle-user-round", home:"overview"},
    developer: {label:"开发者中心", kind:"应用工作区", icon:"square-terminal", home:"apps"},
    admin: {label:"管理控制台", kind:"管理工作区", icon:"panels-top-left", home:"overview"},
    auth: {label:"账号访问",kind:"登录与授权",icon:"fingerprint",home:"login"}
  };
  const groupMap = {
    account: [
      ["个人空间",[["overview","账号概览","layout-dashboard"],["applications","已授权应用","blocks"]]],
      ["账号安全",[["security","登录与安全","shield-check"],["connections","身份绑定","link-2"],["sessions","登录设备","monitor-smartphone"]]]
    ],
    developer: [["开发工作区",[["apps","我的应用","blocks"],["create","创建应用","plus"]]]],
    admin: [
      ["管理工作区",[["overview","管理概览","layout-dashboard"],["users","用户管理","users"],["admin-apps","接入应用","blocks"]]],
      ["身份与策略",[["providers","上游登录配置","network"],["scopes","权限目录","list-checks"],["settings","开户与恢复","sliders-horizontal"]]],
      ["运行管理",[["audit","安全审计","logs"],["brand","品牌外观","palette"]]]
    ]
  };
  const moreRoutes = {
    account:{totp:"验证器设置", recovery:"恢复码", "delete-request":"删除申请", password:"更改密码", "grant-detail":"授权详情"},
    developer:{detail:"应用概览",configuration:"回调与权限",credentials:"应用凭据",integration:"接入配置"},
    admin:{"user-detail":"用户详情","account-recovery":"受控账号恢复"},
    auth:{reset:"重置密码",verify:"验证联系邮箱",upstream:"第三方登录预览"}
  };
  const workspaceForRole = {login:"auth",member:"account",developer:"developer",admin:"admin"};
  const roleProfiles = {
    member:["林知夏","普通用户"],developer:["林知夏","应用开发者"],admin:["林知夏","系统管理员"]
  };
  const helper = (area,page) => (groupMap[area]||[]).flatMap(([,items])=>items).find(item=>item[0]===page);
  const pageName = (area,page) => helper(area,page)?.[1] || moreRoutes[area]?.[page] ||
       menus[area]?.find(item=>item[0]===page)?.[1] || "详情";
  const allowable = (area) => area==="auth" || (area==="account" ? AuthModel.known(state) :
       area==="developer" ? AuthModel.developer(state) : area==="admin" && AuthModel.admin(state));
  function isAuthorizedPage(){
    return allowable(state.area) || (state.area==="account" && state.page==="totp" && state.phase==="pending");
  }
  function activeParent(area,page){
    if (helper(area,page)) return page;
    if (area==="developer") return "apps";
    if (area==="admin") return "users";
    return page==="grant-detail" ? "applications" : "security";
  }
  function navigation(area) {
    return (groupMap[area]||[]).map(([label,items])=>'<div class="rail-group"><p>'+label+'</p>'+items.map(([page,text,glyph])=>
      '<button class="rail-link'+(activeParent(area,state.page)===page?' selected':'')+'" data-action="NAV" data-area="'+area+'" data-page="'+page+'"'+
      (state.page===page?' aria-current="page"':'')+'>'+icon(glyph,18)+'<span>'+text+'</span></button>').join("")+'</div>').join("");
  }

  const topPages={
    account:["overview","security","applications","connections","sessions"],
    developer:["apps","create"],
    admin:["overview","users","admin-apps","providers","audit"]
  };
  function topNavigation(area) {
    const compact={overview:"概览",applications:"授权应用",security:"登录与安全",connections:"身份绑定",sessions:"登录设备",providers:"登录方式"};
    return (topPages[area]||[]).map(page=>{
      const item=helper(area,page);
      const active=state.area===area && activeParent(area,state.page)===page;
      return '<button type="button" data-action="NAV" data-area="'+area+'" data-page="'+page+'"'+(active?' aria-current="true"':'')+'>'+esc(compact[page]||item[1])+'</button>';
    }).join("");
  }

  const listPages = new Set(["applications","apps","users","audit","providers","admin-apps","sessions"]);
  let previewList = {key:"",mode:"ready"}, previousKey="", applyingHistory=false;
  const resetExtras = () => { window.reviewAccount?.reset?.();window.reviewAdmin?.reset?.();previewList={key:"",mode:"ready"}; };
  pageBody = function productPage(){
    window.reviewAccount?.observe?.(state);
    if (!["developer","admin"].includes(state.area) || state.service==="down" || !isAuthorizedPage() || state.page==="account-recovery") window.reviewAdmin?.leave?.(state);
    const key=state.area+"/"+state.page;
    if(key!==previewList.key) previewList={key,mode:"ready"};
    listMode.value=previewList.mode;
    listMode.disabled=!listPages.has(state.page);
    if(!isAuthorizedPage()) return '<section class="system-state">'+icon("lock-keyhole",32)+title("当前账号无权查看此页面","请返回有权使用的工作区，或使用具备相应权限的账号登录。")+
        navButton("返回账号中心","overview","account")+button("前往登录","NAV",{page:"login",area:"auth"})+'</section>';
    if(state.service==="down") return '<section class="system-state">'+icon("cloud",32)+title("服务暂不可用","连接恢复后，可在此重新读取数据。")+button("重试连接","RETRY",{},true)+'</section>';
    if(listPages.has(state.page) && previewList.mode!=="ready"){
      const states={loading:["正在加载","正在读取列表，请稍候。"],empty:["暂无记录","当前列表中还没有记录。"],error:["读取失败","连接暂时中断，可以重试。"],unauthorized:["没有访问权限","当前账号无权读取这份列表。"]};
      const [head,sub]=states[previewList.mode];
      return '<section class="system-state" role="status">'+icon(previewList.mode==="unauthorized"?"lock-keyhole":"list",30)+title(head,sub)+
        (previewList.mode==="error"?'<button data-review-read class="primary">重试</button>':'')+'</section>';
    }
    return window.reviewAccount?.page?.(state) ?? window.reviewAdmin?.page?.(state) ?? originalPage();
  };
  function currentPath(){
    return "#/"+[state.area,state.page].map(encodeURIComponent).join("/");
  }
  function updateHistory(){
    const key=currentPath();
    if(key===previousKey) return;
    if(!applyingHistory){
      if(!previousKey) history.replaceState(null,"",key);
      else history.pushState(null,"",key);
    }
    previousKey=key;
    window.scrollTo(0,0);
  }
  function parseRoute(){
    const [,area,page] = location.hash.split("/");
    if(!workspaces[area] || !page) return null;
    if(!helper(area,page) && !moreRoutes[area]?.[page] && !menus[area]?.some(([id])=>id===page)) return null;
    return {area,page};
  }

  const iconSlots = (root=document) => root.querySelectorAll("[data-icon]").forEach(el=>{
    if(!el.firstElementChild) el.innerHTML=icon(el.dataset.icon,18);
  });
  const showDialog=(el,focus)=>{if(!el.open) el.showModal();(focus || el.querySelector("button,input"))?.focus();};
  const openPreview=()=>showDialog(panel,panel.querySelector("[data-sample=member]"));
  function fillProfile(){
    const [name,role]=roleProfiles[state.actor]||roleProfiles.member;
    $("profile-body").innerHTML='<div class="person-card"><span class="suite-avatar">'+esc(name[0])+'</span><div><strong>'+esc(name)+'</strong><small>'+esc(role)+'</small></div></div>'+
       '<button data-destination="account/security">'+icon("shield-check")+'登录与安全</button><button data-action="LOGOUT">'+icon("log-out")+'退出当前账号</button><hr><button data-open-preview>'+icon("sliders-horizontal")+'预览身份与场景</button>';
  }
  function fillWorkspaces(){
    $("workspace-body").innerHTML=Object.entries(workspaces).filter(([area])=>area!=="auth" && allowable(area)).map(([area,w])=>
       '<button data-destination="'+area+'/'+w.home+'">'+icon(w.icon)+'<span>'+w.label+'</span>'+(state.area===area?icon("check",16):'')+'</button>').join("")+
       '<hr><button data-open-preview>'+icon("users")+'切换预览身份</button>';
  }
  const searchRoutes=()=>Object.keys(groupMap).filter(allowable).flatMap(area=>groupMap[area].flatMap(([,items])=>items.map(([page,label,glyph])=>({area,page,label,glyph}))));
  function search(value){
    const q=value.trim().toLowerCase();
    const found=searchRoutes().filter(({label,page,area})=>(label+" "+page+" "+area+" "+workspaces[area].label).toLowerCase().includes(q));
    $("command-results").innerHTML=found.length?found.map(({area,page,label,glyph})=>'<button data-destination="'+area+'/'+page+'">'+icon(glyph)+'<strong>'+label+'</strong><small>'+workspaces[area].label+'</small>'+icon("chevron-right",15)+'</button>').join(""):'<p class="empty-search">没有匹配的页面，试试“安全”或“应用”。</p>';
  }
  function openSearch(){
    if(state.area==="auth") return;
    $("command-input").value=""; search("");showDialog($("suite-search-dialog"),$("command-input"));
  }
  function selectSample(sample,loginPolicy={}){
    resetExtras(); scenarioIndex=0; stepIndex=0;
    const area=workspaceForRole[sample];
    state = sample==="login" ? Object.assign(AuthModel.initial(),loginPolicy) :
      AuthModel.reduce(AuthModel.initial(),{type:"FIXTURE",actor:sample,area,page:workspaces[area].home});
    render(); $("content").focus({preventScroll:true});
  }
  function renderVisuals(){
    document.body.dataset.area=state.area;document.body.dataset.page=state.page;
    const navArea=isAuthorizedPage() ? state.area : (AuthModel.known(state) ? "account" : "auth");
    const w=workspaces[navArea]||workspaces.auth;
    const brand=window.reviewAdmin?.brand?.(state);
    document.querySelectorAll(".brand strong").forEach(el=>{el.textContent=brand?.name||"JAuth Hub";});
    document.querySelectorAll(".brand-mark").forEach(el=>{
      const mark=brand?.mark;
      if(mark && mark!=="J"){el.textContent=mark;} else if(!el.querySelector("i")) el.innerHTML='<i></i><i></i>';
    });
    const color=brand?.color;
    if(color && /^#[0-9a-f]{6}$/i.test(color)) document.documentElement.style.setProperty("--brand",color);
    else document.documentElement.style.removeProperty("--brand");
    $("workspace-name").textContent=w.label;
    document.querySelector(".foot-brand").textContent=brand?.name||"JAuth Hub";
    $("crumb-home").textContent=w.label;$("crumb-now").textContent=isAuthorizedPage()?pageName(state.area,state.page):"访问受限";
    $("sidebar").innerHTML=topNavigation(navArea);$("mobile-links").innerHTML=navigation(navArea);
    const locationBar=document.querySelector(".site-location");
    locationBar.hidden=state.area==="auth"||state.page===w.home;
    $("open-profile").textContent=(roleProfiles[state.actor]||roleProfiles.member)[0][0];
    $("open-profile").hidden=!AuthModel.known(state);
    document.title=pageName(state.area,state.page)+" · "+(brand?.name||"JAuth Hub");
    fillWorkspaces();fillProfile();
    const quiet=state.notice===AuthModel.initial().notice || state.notice?.startsWith("已载入明确标注") || state.notice?.startsWith("已进入");
    const msg=state.notice && !quiet ? '<div class="notice status" role="status">'+icon("info",16)+'<span>'+esc(state.notice)+'</span></div>':"";
    $("content").innerHTML=msg+pageBody();
    iconSlots();updateHistory();
  }
  renderProduct=renderVisuals;

  $("open-review").onclick=openPreview;
  $("close-review").onclick=()=>panel.close();
  $("switch-workspace").onclick=()=>showDialog($("suite-workspaces"));
  $("open-profile").onclick=()=>showDialog($("suite-profile"));
  $("open-nav").onclick=()=>showDialog($("suite-nav"));
  $("open-search").onclick=openSearch;
  $("crumb-home").onclick=()=>{const area=isAuthorizedPage()?state.area:(AuthModel.known(state)?"account":"auth");dispatch({type:"NAV",area,page:workspaces[area].home});};
  $("brand-home").onclick=()=>$("crumb-home").click();
  $("command-input").oninput=event=>search(event.target.value);
  $("command-input").onkeydown=event=>{
    if(event.key==="ArrowDown"){event.preventDefault();$("command-results").querySelector("button")?.focus();}
    if(event.key==="Enter"){$("command-results").querySelector("button")?.click();}
  };
  $("command-results").onkeydown=event=>{
    if(!["ArrowDown","ArrowUp"].includes(event.key)) return;
    event.preventDefault(); const buttons=Array.from($("command-results").querySelectorAll("button"));
    const index=buttons.indexOf(document.activeElement)+(event.key==="ArrowDown"?1:-1);
    if(index<0) $("command-input").focus();else buttons[Math.min(index,buttons.length-1)]?.focus();
  };
  listMode.onchange=()=>{previewList={key:state.area+"/"+state.page,mode:listMode.value};render();};
  document.addEventListener("click",event=>{
    const el=event.target.closest("button");if(!el)return;
    const host=el.closest("dialog");
    if(el.dataset.close){$(el.dataset.close)?.close();return;}
    if(el.hasAttribute("data-open-preview")){host?.close();openPreview();return;}
    if(el.dataset.destination){const [area,page]=el.dataset.destination.split("/");host?.close();dispatch({type:"NAV",area,page});$("content").focus({preventScroll:true});return;}
    if(el.hasAttribute("data-provider-preview") && AuthModel.admin(state)){
      const {localSignup,externalSignup,mailPolicy}=state;
      selectSample("login",{localSignup,externalSignup,mailPolicy});return;
    }
    if(el.dataset.sample){panel.close();selectSample(el.dataset.sample);return;}
    if(el.hasAttribute("data-review-read")){previewList.mode="ready";render();return;}
    if(el.hasAttribute("data-scene") || el.hasAttribute("data-restart") || el.id==="reset")resetExtras();
    if(host?.id==="suite-nav" || host?.id==="suite-profile")host.close();
  },true);
  document.addEventListener("keydown",event=>{
    if((event.ctrlKey||event.metaKey) && event.key.toLowerCase()==="k" && !document.querySelector("dialog[open]")){
      event.preventDefault();openSearch();
    }
  });
  window.addEventListener("hashchange",()=>{
    const dest=parseRoute();if(!dest||currentPath()===location.hash)return;
    applyingHistory=true;try{dispatch({type:"NAV",...dest});}finally{applyingHistory=false;}
  });
  const first=parseRoute();
  state=first?.area==="auth" ? AuthModel.initial() :
    AuthModel.reduce(AuthModel.initial(),{type:"FIXTURE",actor:"member",area:"account",page:"overview"});
  if(first)state=AuthModel.reduce(state,{type:"NAV",...first});
  iconSlots();render();
})();
