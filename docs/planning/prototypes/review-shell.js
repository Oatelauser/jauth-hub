/* The review controls are separate from the product navigation. */
(() => {
  const panel = document.getElementById("review-panel");
  const openPanel = () => {
    if (!panel.open) panel.showModal();
    panel.querySelector("[data-sample]")?.focus();
  };
  const sampleButtons = ["login", "member", "developer", "admin"];
  const menuBeforeExtras = menus.admin.some(item => item[0] === "brand");
  if (!menuBeforeExtras) menus.admin.push(["brand", "品牌外观", "/admin/branding"]);
  const listModes = new Set(["applications", "apps", "users", "audit", "providers"]);
  const listState = document.getElementById("review-list-state");
  let listView = {key:"", mode:"ready"};
  listState.addEventListener("change", () => {
    listView = {key:state.area + "/" + state.page,mode:listState.value};
    render();
  });
  const basePage = pageBody;
  function canAccessArea() {
    if (state.area === "admin") return AuthModel.admin(state);
    if (state.area === "developer") return AuthModel.developer(state);
    if (state.area === "account") return AuthModel.known(state) || (state.page === "totp" && state.phase === "pending");
    return true;
  }
  const resetExtras = () => {
    window.reviewAccount?.reset?.();
    window.reviewAdmin?.reset?.();
  };
  pageBody = function reviewPageBody() {
    window.reviewAccount?.observe?.(state);
    if (!["developer","admin"].includes(state.area) || state.service === "down" || !canAccessArea() || state.page === "account-recovery") {
      window.reviewAdmin?.leave?.(state);
    }
    const key = state.area + "/" + state.page;
    if (key !== listView.key) listView = {key,mode:"ready"};
    listState.value = listView.mode;
    listState.disabled = !listModes.has(state.page);
    if (!canAccessArea()) return basePage();
    if (state.service === "down") {
      return '<div class="card">'+title("服务暂不可用","当前操作尚未完成。连接恢复后，请重新检查状态并手动继续。")+button("恢复演示连接","RETRY",{},true)+'</div>';
    }
    if (listModes.has(state.page) && listView.mode !== "ready") {
      const states = {
        loading:["正在加载","正在读取列表，请稍候。"],
        empty:["暂无记录","当前列表为空。"],
        error:["读取失败","暂时无法读取列表，可以重试。"],
        unauthorized:["没有访问权限","当前账号无权查看此列表。"]
      };
      const [heading, message] = states[listView.mode];
      const action = listView.mode === "error" ? '<button type="button" data-review-read>重试</button>' : '';
      return '<section class="card" role="status">'+title(heading,message)+action+'</section>';
    }
    return window.reviewAccount?.page?.(state) ?? window.reviewAdmin?.page?.(state) ?? basePage();
  };
  renderProduct = function reviewProduct() {
    document.body.dataset.area = state.area;
    const liveBrand = window.reviewAdmin?.brand?.(state);
    document.querySelector(".brand strong").textContent = liveBrand?.name || "JAuth Hub";
    document.querySelector(".brand-mark").textContent = liveBrand?.mark || "J";
    if (liveBrand?.color && /^#[0-9a-f]{6}$/i.test(liveBrand.color)) {
      document.documentElement.style.setProperty("--brand", liveBrand.color);
    } else {
      document.documentElement.style.removeProperty("--brand");
    }
    const eligible = ["account","developer","admin"].filter(area =>
      area === "account" ? AuthModel.known(state) : area === "developer" ? AuthModel.developer(state) : AuthModel.admin(state)
    );
    $("areas").innerHTML = eligible.map(area =>
      '<button type="button" data-area="'+area+'" class="'+(state.area===area?"active":"")+'" aria-current="'+(state.area===area?"page":"false")+'">'+esc(areaNames[area])+'</button>'
    ).join("");
    const section = menus[state.area] || [];
    $("sidebar").innerHTML = '<div class="caption">'+esc(areaNames[state.area])+'</div>'+section.map(([page, label]) =>
      '<button type="button" data-action="NAV" data-area="'+esc(state.area)+'" data-page="'+esc(page)+'" class="'+(state.page===page?"active":"")+'" aria-current="'+(state.page===page?"page":"false")+'">'+esc(label)+'</button>'
    ).join("");
    const landed = state.notice === AuthModel.initial().notice || state.notice?.startsWith("已载入明确标注") || state.notice?.startsWith("已进入");
    const message = state.notice && !landed ? '<div class="status" role="status">'+esc(state.notice)+'</div>' : '';
    $("content").innerHTML = message + pageBody();
  };
  document.getElementById("open-review").addEventListener("click", openPanel);
  document.getElementById("open-review-footer").addEventListener("click", openPanel);
  document.getElementById("close-review").addEventListener("click", () => panel.close());
  document.addEventListener("click", (event) => {
    const target = event.target.closest("button");
    if (!target) return;
    if (target.hasAttribute("data-review-read")) { listView.mode="ready"; render(); return; }
    if (target.hasAttribute("data-scene") || target.hasAttribute("data-restart") || target.id === "reset") resetExtras();
    if (!sampleButtons.includes(target.dataset.sample)) return;
    resetExtras();
    const role = target.dataset.sample;
    scenarioIndex = 0;
    stepIndex = 0;
    if (role === "login") {
      state = AuthModel.initial();
    } else {
      const area = role === "member" ? "account" : role;
      state = AuthModel.reduce(AuthModel.initial(), {type:"FIXTURE",actor:role,area,page:menus[area][0][0]});
    }
    panel.close();
    render();
    $("content").focus();
  }, true);
  panel.addEventListener("close", () => document.getElementById("open-review").focus());
  render();
})();
