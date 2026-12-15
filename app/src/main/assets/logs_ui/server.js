// 网页服务相关逻辑：请求日志列表、渲染卡片、触发下载/生成
//
// 约定后端接口（访问码由首次进入时的 Cookie 带着，这里的请求都不用再管）：
// - GET /api/logs/list -> JSON Array [{ name, size, lastModified, type }]
// - GET /api/logs/{filename} -> 下载（保持原文件名）
// - POST /api/logs/create-manual-and-download -> 生成并下载
// - POST /api/diagnostics/export -> 生成诊断包（设备/编解码/网络/日志的 zip）并下载
// - GET /api/diagnostics/{filename} -> 下载已生成的诊断包（电视端生成后扫码用）

(function () {
  "use strict";

  function $(id) {
    return document.getElementById(id);
  }

  function inferTypeFromName(name) {
    if (typeof name !== "string") return "unknown";
    if (name.startsWith("logs_manual_")) return "manual";
    if (name.startsWith("logs_crash_")) return "crash";
    return "unknown";
  }

  // 显示名称：去掉前缀，格式化日期时间
  function formatDisplayName(name) {
    if (typeof name !== "string") return "";

    var s = name;
    if (s.startsWith("logs_manual_")) s = s.substring("logs_manual_".length);
    if (s.startsWith("logs_crash_")) s = s.substring("logs_crash_".length);

    // 日期格式化：2026-02-20 -> 2026/02/20
    s = s.replace(/^(\d{4})-(\d{2})-(\d{2})/, "$1/$2/$3");
    // 日期与时间之间的下划线替换为空格
    s = s.replace(/_/g, " ");
    return s;
  }

  async function fetchLogList() {
    var resp = await fetch("/api/logs/list", { cache: "no-store" });
    if (!resp.ok) {
      var text = "";
      try {
        text = await resp.text();
      } catch (e) {
        text = "";
      }
      throw new Error("list failed: " + resp.status + (text ? " " + text : ""));
    }
    var data = await resp.json();
    return Array.isArray(data) ? data : [];
  }

  function clearNode(node) {
    while (node.firstChild) node.removeChild(node.firstChild);
  }

  function makeLogCard(item) {
    var originalName = item && item.name ? String(item.name) : "";
    var displayName = formatDisplayName(originalName);

    var card = document.createElement("mdui-card");
    card.className = "log-card";
    card.setAttribute("clickable", "");

    var downloadBtn = document.createElement("mdui-button-icon");
    downloadBtn.className = "download-btn";
    downloadBtn.setAttribute("icon", "download");
    downloadBtn.setAttribute("selectable", "");
    downloadBtn.setAttribute("href", "/api/logs/" + encodeURIComponent(originalName));
    downloadBtn.setAttribute("download", originalName);

    var bar = document.createElement("div");
    bar.className = "bar";

    var left = document.createElement("div");
    left.className = "side side--left";
    left.appendChild(downloadBtn);

    var title = document.createElement("div");
    title.className = "log-name";
    title.textContent = displayName || originalName;

    var right = document.createElement("div");
    right.className = "side side--right";
    right.setAttribute("aria-hidden", "true");

    bar.appendChild(left);
    bar.appendChild(title);
    bar.appendChild(right);
    card.appendChild(bar);

    return card;
  }

  function renderList(container, items) {
    clearNode(container);
    for (var i = 0; i < items.length; i++) {
      container.appendChild(makeLogCard(items[i]));
    }
  }

  function splitItems(items) {
    var manual = [];
    var crash = [];

    for (var i = 0; i < items.length; i++) {
      var it = items[i] || {};
      var type = it.type || inferTypeFromName(it.name);
      if (type === "manual") manual.push(it);
      else if (type === "crash") crash.push(it);
    }

    manual.sort(function (a, b) {
      return (b.lastModified || 0) - (a.lastModified || 0);
    });
    crash.sort(function (a, b) {
      return (b.lastModified || 0) - (a.lastModified || 0);
    });
    return { manual: manual, crash: crash };
  }

  var state = {
    manualListId: null,
    crashListId: null,
  };

  async function refresh() {
    var manualEl = $(state.manualListId);
    var crashEl = $(state.crashListId);
    if (!manualEl || !crashEl) return;

    var items = await fetchLogList();
    var split = splitItems(items);
    renderList(manualEl, split.manual);
    renderList(crashEl, split.crash);
  }

  // 生成并下载手动日志。这是有副作用的操作，服务端只接受 POST：
  // 浏览器的预加载、爬虫的探测请求发不出 POST，不会在用户不知情时生成一堆日志
  function postAndDownload(action) {
    var form = document.createElement("form");
    form.method = "post";
    form.action = action;
    form.target = "_blank";
    document.body.appendChild(form);
    form.submit();
    document.body.removeChild(form);
  }

  async function createManualAndDownload() {
    postAndDownload("/api/logs/create-manual-and-download");
    setTimeout(function () {
      refresh().catch(function () { });
    }, 1500);
  }

  // 生成并下载诊断包：要在电视上跑 logcat / getprop / 网络探测，耗时数秒，
  // 新标签页会一直等着响应；失败时服务端回 500 文本，用户在新标签页能看到
  function exportDiagnostics() {
    postAndDownload("/api/diagnostics/export");
  }

  function init(opts) {
    state.manualListId = opts && opts.manualListId ? opts.manualListId : "manualLogList";
    state.crashListId = opts && opts.crashListId ? opts.crashListId : "crashLogList";
    refresh().catch(function () { });
  }

  window.LogService = {
    init: init,
    refresh: refresh,
    createManualAndDownload: createManualAndDownload,
    exportDiagnostics: exportDiagnostics
  };
})();
