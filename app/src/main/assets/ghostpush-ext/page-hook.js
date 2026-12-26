(() => {
  if (window.__GHOST_PUSH_HOOKED__) return;
  window.__GHOST_PUSH_HOOKED__ = true;

  const APP_ID = "139cf409-0465-4955-8469-6c883b62f06a";
  let capturedSyncToken = "";
  let capturedAppVersion = "";
  let capturedBuild = "";
  let capturedClientId = "";
  let statusInterval = null;
  let lastEmittedKey = "";

  function trySetToken(st) {
    if (typeof st === "string" && st.length > 20 && st !== capturedSyncToken) {
      capturedSyncToken = st;
      emitStatus(true);
    }
  }

  function inspectUrl(rawUrl) {
    try {
      const u = new URL(String(rawUrl), location.origin);
      if (!u.hostname.endsWith("appsheet.com")) return;
      const st = u.searchParams.get("syncToken");
      const av = u.searchParams.get("appTemplateVersion");
      const b = u.searchParams.get("build");
      const cid = u.searchParams.get("clientId");
      let changed = false;
      if (st && st !== capturedSyncToken) { capturedSyncToken = st; changed = true; }
      if (av && av !== capturedAppVersion) { capturedAppVersion = av; changed = true; }
      if (b && b !== capturedBuild) { capturedBuild = b; changed = true; }
      if (cid && cid !== capturedClientId) { capturedClientId = cid; changed = true; }
      if (changed) emitStatus(true);
    } catch (_) {}
  }

  function inspectTextForToken(text) {
    if (typeof text !== "string" || !text) return;
    const m1 = /"syncToken"\s*:\s*"([^"]+)"/i.exec(text);
    if (m1) trySetToken(m1[1]);
    const m2 = /[?&]syncToken=([A-Za-z0-9._-]+)/i.exec(text);
    if (m2) trySetToken(decodeURIComponent(m2[1]));
    const m3 = /"AppTemplateVersion"\s*:\s*"([^"]+)"/i.exec(text);
    if (m3 && m3[1] !== capturedAppVersion) { capturedAppVersion = m3[1]; emitStatus(true); }
  }

  function scanOnceForToken() {
    try {
      const entries = performance.getEntriesByType("resource");
      // Scan from newest to oldest so we always pick up the freshest syncToken & appTemplateVersion
      for (let i = entries.length - 1; i >= 0; i--) {
        const e = entries[i];
        if (e && e.name && e.name.includes("appsheet.com")) {
          inspectUrl(e.name);
          if (capturedSyncToken) break;
        }
      }
    } catch (_) {}
  }

  function readSessionUserLogin(model) {
    try {
      const settingsTbl = Array.isArray(model?.Tables)
        ? model.Tables.find((x) => x && x.Name === "_Per User Settings")
        : null;
      const firstRow = settingsTbl?.Rows?.[0];
      const u = firstRow && (firstRow["User Login"] || firstRow["user login"] || firstRow["User"]);
      if (u && String(u).trim()) return String(u).trim().toUpperCase();
    } catch (_) {}
    return "";
  }

  function findRawDataPushSchema(model) {
    try {
      const map = model?.appTemplate?._schemasByTableName;
      if (map && typeof map === "object") {
        if (map["raw data push"]?._allBaseTableAttributes?.length) {
          return map["raw data push"];
        }
        for (const [k, v] of Object.entries(map)) {
          if (k && k.trim().toLowerCase() === "raw data push" && v?._allBaseTableAttributes?.length) {
            return v;
          }
        }
      }
    } catch (_) {}
    return null;
  }

  function decodeAppVersionFromToken(tok) {
    try {
      const parts = String(tok || "").split(".");
      if (parts.length < 2) return "";
      const b64 = parts[1].replace(/-/g, "+").replace(/_/g, "/");
      const json = JSON.parse(atob(b64));
      return json && json.appVersion ? String(json.appVersion) : "";
    } catch (_) {
      return "";
    }
  }

  function emitStatus(force = false) {
    scanOnceForToken();
    const model = window.AppModel;
    const state = window.AppState;
    const schema = findRawDataPushSchema(model);
    const hasSchema = Boolean(schema?._allBaseTableAttributes?.length);
    const colCount = hasSchema ? schema._allBaseTableAttributes.length : 0;
    const appVersion = String(
      capturedAppVersion ||
      state?.AppTemplate?.Version ||
      model?.localState?.appTemplateVersion ||
      decodeAppVersionFromToken(capturedSyncToken) ||
      ""
    );
    const userLogin = readSessionUserLogin(model);
    const key = `${hasSchema}|${Boolean(capturedSyncToken)}|${colCount}|${appVersion}|${userLogin}`;
    if (!force && key === lastEmittedKey) return;
    lastEmittedKey = key;

    window.postMessage({
      __ghostPush: true,
      dir: "to-ext",
      type: "status",
      payload: {
        hasSchema,
        hasSyncToken: Boolean(capturedSyncToken),
        syncToken: capturedSyncToken || "",
        appVersion,
        columnCount: colCount,
        sessionUserLogin: userLogin
      }
    }, location.origin);

    // Once ready, slow polling down to 8s so later AppSheet syncs/version bumps still propagate
    if (hasSchema && capturedSyncToken && statusInterval && !window.__gpSlowPoll) {
      window.__gpSlowPoll = true;
      clearInterval(statusInterval);
      statusInterval = setInterval(() => emitStatus(false), 8000);
    }
  }

  const origFetch = window.fetch;
  window.fetch = function(input, init) {
    let urlStr = "";
    try {
      urlStr = typeof input === "string" ? input : (input?.url || "");
      inspectUrl(urlStr);
      if (init && typeof init.body === "string") inspectTextForToken(init.body);
    } catch (_) {}
    const p = origFetch.apply(this, arguments);
    if (urlStr.includes("appsheet.com") || urlStr.startsWith("/api/")) {
      p.then((resp) => {
        try {
          const hTok = resp.headers.get("x-appsheet-sync-token") || resp.headers.get("sync-token");
          if (hTok) trySetToken(hTok);
          const ct = resp.headers.get("content-type") || "";
          const cl = Number(resp.headers.get("content-length") || "0");
          if (ct.includes("json") && (cl === 0 || cl < 1_000_000)) {
            resp.clone().text().then((t) => {
              if (!t) return;
              if (t.length < 500_000) inspectTextForToken(t);
              else inspectTextForToken(t.slice(0, 15000) + t.slice(-15000));
            }).catch(() => {});
          }
        } catch (_) {}
      }).catch(() => {});
    }
    return p;
  };

  const origOpen = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function(method, url) {
    try {
      this.__gpUrl = String(url || "");
      inspectUrl(this.__gpUrl);
    } catch (_) {}
    return origOpen.apply(this, arguments);
  };
  const origSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.send = function(body) {
    try {
      if (typeof body === "string") inspectTextForToken(body);
      this.addEventListener("load", function() {
        try {
          if (this.__gpUrl && (this.__gpUrl.includes("appsheet.com") || this.__gpUrl.startsWith("/api/"))) {
            const ct = this.getResponseHeader("content-type") || "";
            if (ct.includes("json") && typeof this.responseText === "string") {
              const t = this.responseText;
              if (t.length < 3_000_000) inspectTextForToken(t);
              else inspectTextForToken(t.slice(0, 20000) + t.slice(-20000));
            }
          }
        } catch (_) {}
      });
    } catch (_) {}
    return origSend.apply(this, arguments);
  };

  function lookupOfficialStoreName(appAccount, branchCode) {
    try {
      const model = window.AppModel;
      const storeTable = Array.isArray(model?.Tables)
        ? model.Tables.find((t) => t && t.Name === "account_all_store")
        : null;
      if (!storeTable || !Array.isArray(storeTable.Rows)) return "";
      const wantAcc = String(appAccount || "").trim().toLowerCase();
      const normBr = (s) => String(s || "").trim().replace(/^0+(?=\d)/, "");
      const wantBr = normBr(branchCode);
      if (!wantAcc || !wantBr) return "";
      for (const r of storeTable.Rows) {
        if (!r || typeof r !== "object") continue;
        const rAcc = String(r["ประเภทร้าน"] || "").trim().toLowerCase();
        const rBr = normBr(r["รหัสสาขา"]);
        if (rAcc === wantAcc && rBr === wantBr) {
          const name = String(r["Store"] || "").trim();
          if (name) return name;
        }
      }
    } catch (_) {}
    return "";
  }

  function getLiveContext(reqPayload) {
    const model = window.AppModel;
    const state = window.AppState;
    const schema = findRawDataPushSchema(model);
    if (!schema || !Array.isArray(schema._allBaseTableAttributes)) {
      throw new Error("ยังไม่ได้เปิดหน้า SmoothE MCA หรือยังโหลดข้อมูลแอปไม่เสร็จ");
    }
    const columns = schema._allBaseTableAttributes.map((a, idx) => {
      const m = a.model || {};
      let showIf = null;
      if (m.TypeAuxData) {
        try {
          const aux = JSON.parse(m.TypeAuxData);
          showIf = aux.Show_If || aux.ShowIf || null;
        } catch (_) {}
      }
      return {
        idx,
        name: m.Name || "",
        type: m.Type || "",
        appFormula: m.AppFormula ?? null,
        showIf
      };
    });

    let settingsObj = null;
    const usTable = Array.isArray(model.Tables)
      ? model.Tables.find((t) => t && t.Name === "_Per User Settings")
      : null;
    const usSchema = model?.appTemplate?._schemasByTableName?.["_per user settings"];
    const usRow = usTable?.Rows?.[0];
    if (usRow && typeof usRow === "object") {
      if (Array.isArray(usRow) && usSchema?._allBaseTableAttributes) {
        settingsObj = {};
        usSchema._allBaseTableAttributes.forEach((a, i) => {
          settingsObj[a.model.Name] = usRow[i] ?? "";
        });
      } else {
        settingsObj = usRow.Values || usRow.Data || usRow;
      }
    }

    const sessionUserLogin = String((settingsObj && (settingsObj["User Login"] || settingsObj["user login"])) || "").trim();

    let clientId = capturedClientId;
    if (!clientId) {
      try {
        clientId = String(localStorage.getItem("JeeneeClient") || "").replace(/^"|"$/g, "");
      } catch (_) {}
    }

    const appVersion = capturedAppVersion || state?.AppTemplate?.Version || model.localState?.appTemplateVersion || "";
    const lastSyncTime = model.DataStamp || new Date().toISOString();
    const appStartTime = window.APP_START_TIME ? new Date(window.APP_START_TIME).toISOString() : new Date().toISOString();

    const exactStoreName = reqPayload
      ? lookupOfficialStoreName(reqPayload.appAccount, reqPayload.branchCode)
      : "";

    return {
      columns,
      settings: settingsObj,
      sessionUserLogin,
      exactStoreName,
      appVersion: String(appVersion || ""),
      hasSyncToken: Boolean(capturedSyncToken),
      clientId,
      lastSyncTime,
      appStartTime,
      build: capturedBuild || window.AppSheetJSBuild || ""
    };
  }

  async function invalidateAndSync() {
    capturedSyncToken = "";
    capturedAppVersion = "";
    try { performance.clearResourceTimings(); } catch (_) {}
    emitStatus(true);
    try {
      const syncBtn = document.querySelector(
        "[data-testonly-action='Sync'], [aria-label*='Sync'], [title*='Sync'], .SyncButton"
      );
      if (syncBtn && typeof syncBtn.click === "function") {
        syncBtn.click();
        return { ok: true, triggered: "syncButton" };
      }
    } catch (_) {}
    return { ok: true, triggered: "clearedOnly" };
  }

  async function clearAppSheetCacheOnly() {
    capturedSyncToken = "";
    capturedAppVersion = "";
    try { performance.clearResourceTimings(); } catch (_) {}
    try {
      if (navigator.serviceWorker && navigator.serviceWorker.getRegistrations) {
        const regs = await navigator.serviceWorker.getRegistrations();
        await Promise.all(regs.map((r) => r.unregister().catch(() => {})));
      }
    } catch (_) {}
    try {
      if (window.caches && window.caches.keys) {
        const keys = await window.caches.keys();
        await Promise.all(keys.map((k) => window.caches.delete(k).catch(() => {})));
      }
    } catch (_) {}
    try { sessionStorage.clear(); } catch (_) {}
    return { ok: true };
  }

  async function submitRow(payload) {
    scanOnceForToken();
    const token = capturedSyncToken || String(payload.fallbackSyncToken || "");
    if (!token) {
      throw new Error("ยังไม่มี syncToken สดของวันนี้ — กำลังรอหน้า AppSheet ซิงค์สักครู่");
    }
    const liveVersion = String(
      capturedAppVersion ||
      window.AppState?.AppTemplate?.Version ||
      window.AppModel?.localState?.appTemplateVersion ||
      payload.appVersion ||
      ""
    );
    const nowIso = new Date().toISOString();
    const qs = new URLSearchParams({
      tzOffset: "-420",
      apiLevel: "2",
      isPreview: "false",
      checkCache: "true",
      locale: "en-US",
      location: "null, null",
      appTemplateVersion: liveVersion,
      localVersion: liveVersion,
      timestamp: nowIso,
      requestStartTime: nowIso,
      lastSyncTime: String(payload.lastSyncTime || nowIso),
      appStartTime: String(payload.appStartTime || nowIso),
      dataStamp: nowIso,
      clientId: String(payload.clientId || capturedClientId || ""),
      build: String(payload.build || capturedBuild || ""),
      requestId: String(Math.floor(Math.random() * 90000000) + 10000000),
      mechanism: "Form",
      viewName: "RAW DATA PUSH_Form",
      syncToken: token
    });
    const endpoint = `/api/template/${APP_ID}/table/RAW%20DATA%20PUSH/row?${qs.toString()}`;
    const body = JSON.stringify({
      row: payload.row,
      pii: payload.pii,
      settings: payload.settings ? JSON.stringify(payload.settings) : "{}"
    });
    let resp;
    try {
      resp = await origFetch.call(window, endpoint, {
        method: "POST",
        credentials: "include",
        headers: {
          "Content-Type": "application/json",
          "X-Requested-With": "XMLHttpRequest"
        },
        body
      });
    } catch (netErr) {
      return {
        httpStatus: 0,
        ok: false,
        success: false,
        hasWarning: false,
        errorDescription: String(netErr && netErr.message ? netErr.message : "Network error (Failed to fetch)")
      };
    }
    const text = await resp.text();
    let json = null;
    try { json = JSON.parse(text); } catch (_) {}
    return {
      httpStatus: resp.status,
      ok: resp.ok && Boolean(json && json.Success === true),
      success: Boolean(json && json.Success === true),
      hasWarning: Boolean(json && json.HasWarning),
      errorDescription: (json && json.ErrorDescription) || (resp.ok ? "" : text.slice(0, 300))
    };
  }

  const THAI_MONTHS = ["ม.ค.", "ก.พ.", "มี.ค.", "เม.ย.", "พ.ค.", "มิ.ย.", "ก.ค.", "ส.ค.", "ก.ย.", "ต.ค.", "พ.ย.", "ธ.ค."];

  function formatThaiDateDisplay(raw) {
    const s = String(raw || "").trim();
    const m = /^(\d{1,2})\/(\d{1,2})\/(\d{4})/.exec(s);
    if (!m) return s;
    const mo = parseInt(m[1], 10);
    const dy = parseInt(m[2], 10);
    const yr = parseInt(m[3], 10);
    if (mo >= 1 && mo <= 12) return `${dy} ${THAI_MONTHS[mo - 1]} ${yr}`;
    return s;
  }

  function formatTimestampDisplay(raw) {
    const s = String(raw || "").trim();
    const m = /^(\d{1,2})\/(\d{1,2})\/(\d{4})\s+(\d{1,2}:\d{2}:\d{2})/.exec(s);
    if (!m) return s;
    const mo = parseInt(m[1], 10);
    const dy = parseInt(m[2], 10);
    return `${dy}/${mo}/${m[3]} ${m[4]}`;
  }

  function escapeHtml(str) {
    return String(str ?? "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  }

  function closeDetailOverlay() {
    const existing = document.getElementById("ghostpush-detail-overlay");
    if (existing) {
      existing.remove();
      return { closed: true };
    }
    return { closed: false };
  }

  function renderNativeLikeDetailOverlay(rowObj, schema) {
    closeDetailOverlay();

    // Clone live SmoothE logo from AppSheet header if available
    let logoHtml = `<span style="display:inline-block;background:#166534;color:#fff;font-size:10px;font-weight:700;padding:3px 6px;border-radius:2px;letter-spacing:0.3px;">SMOOTH E</span>`;
    try {
      const imgs = Array.from(document.querySelectorAll("header img, .AppHeader img, [class*='Header'] img, img"));
      const logoImg = imgs.find((im) => im.src && (im.naturalWidth > 0 && im.naturalWidth < 400) && (im.height <= 48 || im.alt?.toLowerCase().includes("smooth") || im.className?.toLowerCase().includes("logo")));
      if (logoImg && logoImg.src) {
        logoHtml = `<img src="${escapeHtml(logoImg.src)}" style="height:22px;width:auto;object-fit:contain;display:block;" />`;
      }
    } catch (_) {}

    const headerFields = [
      { label: "Time stamp", value: formatTimestampDisplay(rowObj["Time stamp"]) },
      { label: "Date and Time", value: formatThaiDateDisplay(rowObj["Date and Time"]) },
      { label: "Store Type", value: rowObj["Store Type"] || "" },
      { label: "เขต", value: rowObj["id account"] || "" },
      { label: "Account", value: rowObj["account"] || "" },
      { label: "ชื่อร้าน", value: rowObj["ชื่อร้าน"] || "" },
      { label: "รหัสสาขา", value: rowObj["รหัสสาขา"] || "" }
    ].filter((f) => String(f.value || "").trim().length > 0);

    // Collect visible SKU OOS / ORDER fields in exact schema order
    const skipNames = new Set([
      "_RowNumber", "id service", "Time stamp", "Date and Time", "Store Type",
      "id account", "account", "ชื่อร้าน", "รหัสสาขา", "LOCATION", "LOCATION2",
      "หมายเหตุ", "ปัญหาที่พบ"
    ]);
    const skuFields = [];
    const attrs = schema?._allBaseTableAttributes || [];
    for (const a of attrs) {
      const name = a?.model?.Name;
      if (!name || skipNames.has(name)) continue;
      if (name.includes("ราคา") || name.includes("ยอดรวม") || name.includes("รวมเงิน") || name.includes("TOTAL") || name.includes("Price")) continue;
      const val = String(rowObj[name] ?? "").trim();
      if (!val) continue;
      const displayName = String(a?.model?.DisplayName || name).replace(/^"|"$/g, "");
      const label = (displayName && !displayName.startsWith("=")) ? displayName : name;
      skuFields.push({ label, value: val });
    }

    const overlay = document.createElement("div");
    overlay.id = "ghostpush-detail-overlay";
    overlay.style.cssText = [
      "position:fixed",
      "inset:0",
      "z-index:2147483647",
      "background:#FFFFFF",
      "display:flex",
      "flex-direction:column",
      "font-family:Roboto,'Noto Sans Thai',-apple-system,BlinkMacSystemFont,sans-serif",
      "color:#212121",
      "-webkit-font-smoothing:antialiased"
    ].join(";");

    const headerRowsHtml = headerFields.map((f) => `
      <div style="margin-bottom:14px;">
        <div style="font-size:12px;color:#757575;line-height:1.35;">${escapeHtml(f.label)}</div>
        <div style="font-size:19px;color:#212121;line-height:1.35;margin-top:2px;font-weight:400;">${escapeHtml(f.value)}</div>
      </div>
    `).join("");

    const skuRowsHtml = skuFields.map((f) => `
      <div style="display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:16px;">
        <div style="min-width:0;flex:1;">
          <div style="font-size:11.5px;color:#757575;line-height:1.35;word-break:break-word;">${escapeHtml(f.label)}</div>
          <div style="font-size:18px;color:#212121;line-height:1.35;margin-top:2px;">${escapeHtml(f.value)}</div>
        </div>
        <div style="width:22px;height:22px;border-radius:999px;background:#616161;color:#FFFFFF;display:flex;align-items:center;justify-content:center;flex-shrink:0;font-size:15px;font-weight:700;line-height:1;">&#8250;</div>
      </div>
    `).join("");

    overlay.innerHTML = `
      <div style="height:52px;padding:0 12px;border-bottom:1px solid #E0E0E0;display:flex;align-items:center;justify-content:space-between;background:#FFFFFF;flex-shrink:0;">
        <div style="display:flex;align-items:center;gap:14px;">
          <button id="gp-overlay-back" type="button" style="border:none;background:transparent;padding:6px;margin:-6px;color:#424242;font-size:22px;line-height:1;cursor:pointer;">&#8592;</button>
          <div>${logoHtml}</div>
        </div>
        <div style="display:flex;align-items:center;gap:18px;color:#424242;">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><path d="M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z"/></svg>
          <svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor"><circle cx="12" cy="5" r="2"/><circle cx="12" cy="12" r="2"/><circle cx="12" cy="19" r="2"/></svg>
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M21 12a9 9 0 1 1-2.64-6.36L21 8"/><path d="M21 3v5h-5"/></svg>
        </div>
      </div>
      <div style="flex:1;overflow-y:auto;padding:14px 16px 24px 16px;background:#FFFFFF;-webkit-overflow-scrolling:touch;">
        ${headerRowsHtml}
        ${skuRowsHtml}
      </div>
      <div style="height:52px;border-top:1px solid #E0E0E0;background:#FFFFFF;display:flex;flex-direction:column;align-items:center;justify-content:center;flex-shrink:0;color:#616161;">
        <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><line x1="8" y1="6" x2="21" y2="6"/><line x1="8" y1="12" x2="21" y2="12"/><line x1="8" y1="18" x2="21" y2="18"/><circle cx="4" cy="6" r="1" fill="currentColor"/><circle cx="4" cy="12" r="1" fill="currentColor"/><circle cx="4" cy="18" r="1" fill="currentColor"/></svg>
        <div style="font-size:11px;margin-top:2px;">Smooth-e</div>
      </div>
    `;

    document.body.appendChild(overlay);
    const backBtn = overlay.querySelector("#gp-overlay-back");
    if (backBtn) backBtn.addEventListener("click", () => closeDetailOverlay());
  }

  function insertLocalPreviewAndOpenDetail(payload) {
    const model = window.AppModel;
    const schema = findRawDataPushSchema(model);
    if (!schema?._allBaseTableAttributes?.length) {
      return { ok: false, reason: "RAW DATA PUSH schema not loaded" };
    }
    const rowArr = payload.row;
    const idService = String(payload.idService || "").trim();
    if (!Array.isArray(rowArr) || !idService) {
      return { ok: false, reason: "missing row or idService" };
    }

    const t = Array.isArray(model?.Tables)
      ? model.Tables.find((x) => x && String(x.Name || "").toUpperCase() === "RAW DATA PUSH")
      : null;
    const existingRows = Array.isArray(t?.Rows) ? t.Rows : [];
    let maxRowNum = existingRows.length;
    for (let i = Math.max(0, existingRows.length - 30); i < existingRows.length; i++) {
      const n = Number(existingRows[i]?._RowNumber);
      if (Number.isFinite(n) && n > maxRowNum) maxRowNum = n;
    }
    const rowObj = {};
    schema._allBaseTableAttributes.forEach((a, idx) => {
      const colName = a?.model?.Name;
      if (!colName) return;
      rowObj[colName] = idx === 0 && !rowArr[idx] ? String(maxRowNum + 1) : String(rowArr[idx] ?? "");
    });

    // Quietly update in-memory table if loaded WITHOUT touching location.hash (prevents AppSheet SPA reload!)
    const targetTables = (model?.Tables || []).filter(
      (tbl) => tbl && Array.isArray(tbl.Rows) &&
        (String(tbl.Name || "").toUpperCase() === "RAW DATA PUSH" || String(tbl.SliceSource || "").toUpperCase() === "RAW DATA PUSH")
    );
    for (const tbl of targetTables) {
      const existingIdx = tbl.Rows.findIndex((r) => r && r["id service"] === idService);
      if (existingIdx >= 0) tbl.Rows[existingIdx] = rowObj;
      else tbl.Rows.push(rowObj);
      if (tbl._rowsByKey && typeof tbl._rowsByKey === "object") {
        tbl._rowsByKey[idService] = rowObj;
      }
    }

    // Render instant, zero-reload, pixel-identical SmoothE MCA Detail view overlay
    renderNativeLikeDetailOverlay(rowObj, schema);
    return { ok: true, idService, mode: "overlay" };
  }

  window.addEventListener("message", async (ev) => {
    if (ev.origin !== location.origin) return;
    const msg = ev.data;
    if (!msg || !msg.__ghostPush || msg.dir !== "to-page") return;
    const reply = (type, data, error = null) => {
      window.postMessage({
        __ghostPush: true,
        dir: "to-ext",
        type,
        reqId: msg.reqId,
        payload: data,
        error
      }, location.origin);
    };
    try {
      if (msg.type === "getStatus") {
        emitStatus(true);
        reply("statusReply", { ok: true });
      } else if (msg.type === "getContext") {
        reply("contextReply", getLiveContext(msg.payload));
      } else if (msg.type === "previewRow") {
        reply("previewReply", insertLocalPreviewAndOpenDetail(msg.payload));
      } else if (msg.type === "closePreview") {
        reply("closePreviewReply", closeDetailOverlay());
      } else if (msg.type === "invalidateToken") {
        const res = await invalidateAndSync();
        reply("invalidateTokenReply", res);
      } else if (msg.type === "clearWebCache") {
        const res = await clearAppSheetCacheOnly();
        reply("clearWebCacheReply", res);
      } else if (msg.type === "submitRow") {
        const res = await submitRow(msg.payload);
        reply("submitReply", res);
      }
    } catch (e) {
      reply(msg.type + "Reply", null, String(e && e.message ? e.message : e));
    }
  });

  statusInterval = setInterval(() => emitStatus(false), 2000);
})();
