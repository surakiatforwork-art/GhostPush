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
    if (capturedSyncToken) return;
    try {
      for (const e of performance.getEntriesByType("resource")) {
        if (e.name && e.name.includes("appsheet.com")) inspectUrl(e.name);
      }
    } catch (_) {}
  }

  function emitStatus(force = false) {
    scanOnceForToken();
    const model = window.AppModel;
    const state = window.AppState;
    const hasSchema = Boolean(model?.appTemplate?._schemasByTableName?.["raw data push"]?._allBaseTableAttributes?.length);
    const colCount = hasSchema ? model.appTemplate._schemasByTableName["raw data push"]._allBaseTableAttributes.length : 0;
    const appVersion = String(capturedAppVersion || state?.AppTemplate?.Version || model?.localState?.appTemplateVersion || "");
    const key = `${hasSchema}|${Boolean(capturedSyncToken)}|${colCount}|${appVersion}`;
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
        columnCount: colCount
      }
    }, location.origin);

    // Stop polling once both schema and syncToken are ready (zero background jank!)
    if (hasSchema && capturedSyncToken && statusInterval) {
      clearInterval(statusInterval);
      statusInterval = null;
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
    if (!capturedSyncToken && (urlStr.includes("appsheet.com") || urlStr.startsWith("/api/"))) {
      p.then((resp) => {
        try {
          const hTok = resp.headers.get("x-appsheet-sync-token") || resp.headers.get("sync-token");
          if (hTok) trySetToken(hTok);
          const ct = resp.headers.get("content-type") || "";
          const cl = Number(resp.headers.get("content-length") || "0");
          // Skip cloning huge >1MB template payloads to prevent mobile RAM spikes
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
      if (!capturedSyncToken) {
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
      }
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
    const schema = model?.appTemplate?._schemasByTableName?.["raw data push"];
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

  async function submitRow(payload) {
    const token = capturedSyncToken || String(payload.fallbackSyncToken || "");
    if (!token) {
      throw new Error("ยังไม่มี syncToken — กรุณาเปิดแท็บ AppSheet แล้วกด Sync 1 ครั้งก่อนส่ง");
    }
    const nowIso = new Date().toISOString();
    const qs = new URLSearchParams({
      tzOffset: "-420",
      apiLevel: "2",
      isPreview: "false",
      checkCache: "true",
      locale: "en-US",
      location: "null, null",
      appTemplateVersion: String(payload.appVersion || capturedAppVersion || ""),
      localVersion: String(payload.appVersion || capturedAppVersion || ""),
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
    const resp = await origFetch.call(window, endpoint, {
      method: "POST",
      credentials: "include",
      headers: {
        "Content-Type": "application/json",
        "X-Requested-With": "XMLHttpRequest"
      },
      body
    });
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

  function findDetailViewName(model) {
    try {
      const views = model?.appTemplate?._viewControlsByName || {};
      for (const [key, v] of Object.entries(views)) {
        const m = v?.model || v;
        if (!m) continue;
        const tbl = String(m.TableName || m.tableName || "").toUpperCase();
        const type = String(m.ViewType || m.Type || m.ControlType || "").toLowerCase();
        const name = String(m.Name || key || "");
        if (tbl === "RAW DATA PUSH" && (type.includes("detail") || name.toLowerCase().includes("detail"))) {
          return name;
        }
      }
    } catch (_) {}
    return "RAW DATA PUSH_Detail";
  }

  function insertLocalPreviewAndOpenDetail(payload) {
    const model = window.AppModel;
    const t = Array.isArray(model?.Tables)
      ? model.Tables.find((x) => x && x.Name === "RAW DATA PUSH")
      : null;
    const schema = model?.appTemplate?._schemasByTableName?.["raw data push"];
    if (!t || !Array.isArray(t.Rows) || !schema?._allBaseTableAttributes) {
      return { ok: false, reason: "RAW DATA PUSH table not loaded" };
    }
    const rowArr = payload.row;
    const idService = String(payload.idService || "").trim();
    if (!Array.isArray(rowArr) || !idService) {
      return { ok: false, reason: "missing row or idService" };
    }

    let maxRowNum = t.Rows.length;
    for (let i = Math.max(0, t.Rows.length - 30); i < t.Rows.length; i++) {
      const n = Number(t.Rows[i]?._RowNumber);
      if (Number.isFinite(n) && n > maxRowNum) maxRowNum = n;
    }
    const rowObj = {};
    schema._allBaseTableAttributes.forEach((a, idx) => {
      const colName = a?.model?.Name;
      if (!colName) return;
      rowObj[colName] = idx === 0 && !rowArr[idx] ? String(maxRowNum + 1) : String(rowArr[idx] ?? "");
    });

    // Insert into RAW DATA PUSH AND any slice backed by RAW DATA PUSH
    const targetTables = (model.Tables || []).filter(
      (tbl) => tbl && Array.isArray(tbl.Rows) && (tbl.Name === "RAW DATA PUSH" || tbl.SliceSource === "RAW DATA PUSH")
    );
    for (const tbl of targetTables) {
      const existingIdx = tbl.Rows.findIndex((r) => r && r["id service"] === idService);
      if (existingIdx >= 0) tbl.Rows[existingIdx] = rowObj;
      else tbl.Rows.push(rowObj);
      // Also update key index map if AppSheet maintains one
      if (tbl._rowsByKey && typeof tbl._rowsByKey === "object") {
        tbl._rowsByKey[idService] = rowObj;
      }
    }

    try {
      if (typeof model.appTemplate?._cacheStore?.clear === "function") {
        model.appTemplate._cacheStore.clear();
      }
      if (typeof schema._cacheStore?.clear === "function") {
        schema._cacheStore.clear();
      }
    } catch (_) {}

    const detailViewName = findDetailViewName(model);
    const storeName = String(rowObj["ชื่อร้าน"] || "");
    const deckHash = "#appName=SmoothEMCA-1285992&group=%5B%5D&page=deck&search=&sort=%5B%7B%22Column%22%3A%22Date+and+Time%22%2C%22Order%22%3A%22Descending%22%7D%5D&table=RAW+DATA+PUSH&view=RAW+DATA+PUSH+ORDER";
    const detailHash = `#appName=SmoothEMCA-1285992&page=detail&row=${encodeURIComponent(idService)}&table=RAW+DATA+PUSH&view=${encodeURIComponent(detailViewName)}`;

    const goDetail = () => {
      location.hash = detailHash;
      try { window.dispatchEvent(new HashChangeEvent("hashchange")); } catch (_) {}
      // Verify Detail rendered; if still on deck list, click matching store row automatically
      setTimeout(() => {
        try {
          const onDetail = document.querySelector(".SlideshowPage__line[data-testonly-column]");
          const bodyTxt = document.body ? document.body.innerText : "";
          if (onDetail && (!storeName || bodyTxt.includes(storeName))) return;
          if (storeName) {
            const items = Array.from(document.querySelectorAll(".DeckRow, [role='listitem'], .ListItem"));
            const hit = items.find((el) => (el.innerText || "").includes(storeName));
            if (hit) hit.click();
          }
        } catch (_) {}
      }, 650);
    };

    // Always step through deck -> detail so AppSheet unmounts any previous Detail controller cleanly
    if (location.hash.includes("page=detail")) {
      location.hash = deckHash;
      try { window.dispatchEvent(new HashChangeEvent("hashchange")); } catch (_) {}
      setTimeout(goDetail, 220);
    } else {
      goDetail();
    }

    return { ok: true, idService, detailViewName, detailHash };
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
