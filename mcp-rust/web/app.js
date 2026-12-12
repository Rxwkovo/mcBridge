"use strict";

const $ = id => document.getElementById(id);
const number = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 1 });
const integer = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 0 });
const clock = new Intl.DateTimeFormat("zh-CN", { timeStyle: "medium" });
const f = (value, unit = "") => Number.isFinite(value) ? number.format(value) + (unit ? " " + unit : "") : "—";
const text = (id, value) => {
  const el = $(id);
  if (el) el.textContent = value;
};
const short = value => String(value ?? "").replace(/^minecraft:|^create:/, "");

const element = (tag, value, css) => {
  const node = document.createElement(tag);
  if (value !== undefined && value !== null) node.textContent = value;
  if (css) node.className = css;
  return node;
};

const alertNames = {
  connection: "连接状态",
  monitor_unavailable: "监控接口暂不可用",
  monitor_read_failed: "区域采集失败",
  history_gap: "历史样本有缺口",
  source_gap: "源端报告采样缺口",
  device_unavailable: "设备暂不可用",
  meter_unavailable: "计量器暂不可用",
  overstress: "动力网络过载告警",
  drive_stopped: "动力设备停转告警",
  history_unavailable: "本地历史写入失败",
};

// 状态管理
let data = { devices: [], networks: [], edges: [], meters: [], monitors: [], series: [], alerts: [] };
let deviceId = "";
let networkId = "";
let layout = "";
let shownDevices = [];
let plotted = [];
let curve = [];
let trendRequest = 0;
let polling = false;
let deviceSearchQuery = "";
let hoveredPoint = null;

// 画布摄像机状态
const camera = { x: 0, z: 0, scale: 20 };

function toast(msg) {
  const el = $("toast");
  if (!el) return;
  el.textContent = msg;
  el.hidden = false;
  clearTimeout(el._timer);
  el._timer = setTimeout(() => { el.hidden = true; }, 2200);
}

function list(id, rows, empty, make) {
  const container = $(id);
  if (!container) return;
  container.replaceChildren(...(rows.length ? rows.map(make) : [element("p", empty, "muted")]));
}

function options(id, rows, placeholder) {
  const select = $(id);
  if (!select) return;
  const signature = JSON.stringify([rows, placeholder]);
  if (select.dataset.options === signature) return;
  select.dataset.options = signature;
  const prior = select.value;
  select.replaceChildren();
  if (placeholder) select.add(new Option(placeholder, ""));
  for (const [key, label] of rows) select.add(new Option(label, key));
  if ([...select.options].some(option => option.value === prior)) {
    select.value = prior;
  }
}

function pair(tag, title, detail, css) {
  const node = element(tag, undefined, css);
  node.append(element("strong", title), element("small", detail));
  return node;
}

function coordinates({ position: { x, y, z } }) {
  return [x, y, z].join(" / ");
}

// 遥测数据渲染主管道
function render(result) {
  data = { devices: [], networks: [], edges: [], meters: [], monitors: [], series: [], alerts: [], ...result };
  const { status, devices, networks, meters, monitors, timestamp } = data;
  const online = status === "online";

  // 连接状态指示灯与状态文本
  const lamp = $("connection-light");
  if (lamp) {
    lamp.className = "lamp " + (online ? "lamp-online" : status === "connecting" ? "lamp-connecting" : "lamp-offline");
  }
  text("connection-text", online ? "Minecraft 已连接 (在线)" : status === "unauthorized" ? "凭据未授权" : status === "connecting" ? "正在建立连接..." : "Minecraft 离线 (等待服务)");
  text("sample-time", timestamp ? clock.format(timestamp) : "等待采样");
  text("cadence", data.intervalSeconds ? "采样周期 " + data.intervalSeconds + " s" : "本地采集");
  text("game-version", [data.minecraft?.version, data.minecraft?.loader].filter(Boolean).join(" · ") || "MC 遥测宿主");
  text("scope", online ? (devices.length ? "实时动力网络、方块转速与物料边界流量" : "已连接游戏，等待配置监控区域或点位采样") : "等待 Minecraft Bridge 本地遥测响应");

  // 计数与指标更新
  text("device-count", online ? integer.format(devices.length) : "—");
  text("monitor-count", online ? String(monitors.length) : "—");
  text("network-count", online ? String(networks.length) : "—");

  // 当前选中动力网络与应力汇总
  const shown = networks.some(row => row.id === networkId) ? networks.filter(row => row.id === networkId) : networks;
  const sum = key => {
    const values = shown.map(row => row[key]).filter(Number.isFinite);
    return values.length ? values.reduce((total, value) => total + value, 0) : null;
  };

  const stressVal = sum("stressSU");
  const capacityVal = sum("capacitySU");
  text("stress", f(stressVal, "SU"));
  text("capacity", capacityVal === null ? "容量未观测" : "观测总容量 " + f(capacityVal, "SU"));

  // 应力负荷进度条与百分比计算
  const stressPercentEl = $("stress-percent");
  const stressBarEl = $("stress-bar");
  if (stressVal !== null && capacityVal !== null && capacityVal > 0) {
    const pct = Math.min(Math.round((stressVal / capacityVal) * 100), 999);
    if (stressPercentEl) {
      stressPercentEl.textContent = pct + "% 负荷";
      stressPercentEl.style.color = pct > 100 ? "var(--danger)" : pct > 80 ? "var(--amber)" : "var(--blue)";
    }
    if (stressBarEl) {
      stressBarEl.style.width = Math.min(pct, 100) + "%";
    }
  } else {
    if (stressPercentEl) stressPercentEl.textContent = "—% 负荷";
    if (stressBarEl) stressBarEl.style.width = "0%";
  }

  // 转速汇总
  const speeds = devices.map(row => row.kinetic?.rpm).filter(Number.isFinite);
  text("rpm", f(speeds.length ? Math.max(...speeds.map(Math.abs)) : null, "RPM"));

  // 物流边界流量汇总
  const rates = meters.filter(row => Number.isFinite(row.perMinute));
  text("throughput", rates.length === 1 ? f(rates[0].perMinute, "件/分") : rates.length > 1 ? f(rates.length, "条边界流") : "—");
  text("meter-caption", rates.length === 1 ? short(rates[0].itemId) + " · 已观测交付边界" : rates.length ? "多条生产边界独立计量中" : "需要已配置的边界计量器");

  // 监控范围列表
  list("monitor-list", monitors, "暂无已授权的监控区域", row =>
    pair("div", row.name || row.monitorId, short(row.dimension) + (row.paused ? " · 已暂停采样" : " · 正常巡检"), "list-item"));

  // 动力网络列表
  const clearNetBtn = $("clear-network-filter");
  if (clearNetBtn) clearNetBtn.hidden = !networkId;

  list("network-list", networks, "暂无动力网络样本", row => {
    const isOverstressed = row.stressSU > row.capacitySU && row.capacitySU > 0;
    const item = pair("button", "网络 " + String(row.networkId).slice(-8),
      f(row.stressSU, "SU") + " / " + f(row.capacitySU, "SU") + " · " + (row.members?.length ?? 0) + " 点位" + (isOverstressed ? " [过载]" : ""));
    item.type = "button";
    item.setAttribute("aria-pressed", String(row.id === networkId));
    item.onclick = () => {
      networkId = networkId === row.id ? "" : row.id;
      if (networkId) $("dimension").value = row.dimension;
      render(data);
      fit();
    };
    return item;
  });

  // 维度下拉选择
  const dims = [...new Set(devices.map(row => row.dimension))];
  options("dimension", dims.map(id => [id, short(id)]), dims.length ? "" : "暂无可用维度");
  const currentDim = $("dimension").value;
  text("active-dim-tag", currentDim ? short(currentDim) : "全部维度");
  text("filter-status-tag", networkId ? "动力网络 " + String(networkId).slice(-8) : "全景总览");

  // 设备下拉选择
  updateDeviceDropdown();

  // 时序指标下拉
  options("series", data.series.map(row => [row.id, short(row.label)]), data.series.length ? "" : "暂无历史指标");
  if (!$("series").value && data.series.length > 0) {
    $("series").value = data.series[0].id;
  }

  // 详情、诊断告警与边界计量
  detail();
  text("alert-count", String(data.alerts.length));
  list("alerts", data.alerts, online ? "系统运行稳定，未检测到异常" : "等待连接至 Minecraft 服务端", row => {
    const isDanger = ["overstress", "connection", "drive_stopped"].includes(row.kind);
    const item = pair("div", alertNames[row.kind] ?? row.kind, row.message || row.status || row.device || row.monitorId || "",
      "alert-item " + (isDanger ? "danger" : "warning"));
    if (row.device) {
      item.style.cursor = "pointer";
      item.title = "点击定位设备: " + row.device;
      item.onclick = () => {
        deviceId = row.device;
        const dev = data.devices.find(d => d.id === deviceId);
        if (dev && dev.dimension) {
          const dimSelect = $("dimension");
          if (dimSelect && dimSelect.value !== dev.dimension) {
            networkId = "";
          }
          if (dimSelect) dimSelect.value = dev.dimension;
        }
        if (networkId) {
          const net = data.networks.find(n => n.id === networkId);
          if (!net || !net.members?.includes(deviceId)) {
            networkId = "";
          }
        }
        render(data);
      };
    }
    return item;
  });

  list("meters", meters, "暂无边界计量器读数", row => {
    const card = element("div", undefined, "meter-card");
    const head = element("div", undefined, "meter-card-head");
    head.append(element("span", short(row.itemId), "meter-item-name"), element("span", f(row.perMinute, "件/分"), "meter-rate"));
    const foot = element("div", undefined, "meter-card-foot");
    foot.append(element("span", "累计 " + f(row.count, "件")), element("span", row.coverage === "partial_boundary_only" ? "Depot → 漏斗" : row.coverage || "已标定边界"));
    card.append(head, foot);
    return card;
  });

  // 拓扑视图布局检查
  const network = networks.find(row => row.id === networkId);
  const members = network ? new Set(network.members) : null;
  shownDevices = devices.filter(row => row.dimension === currentDim && (!members || members.has(row.id)));
  const shownLayout = shownDevices.map(row => row.id).join("|");
  if (shownLayout === layout) {
    graph();
  } else {
    layout = shownLayout;
    fit();
  }
}

// 过滤后的设备下拉构建
function updateDeviceDropdown() {
  const devices = data.devices ?? [];
  const query = deviceSearchQuery.trim().toLowerCase();
  const filtered = query
    ? devices.filter(d => short(d.label).toLowerCase().includes(query) || d.block?.toLowerCase().includes(query) || coordinates(d).includes(query))
    : devices;

  const currentDevice = devices.find(row => row.id === deviceId);
  const dropdownItems = (currentDevice && !filtered.some(row => row.id === deviceId))
    ? [currentDevice, ...filtered]
    : filtered;

  options("devices", dropdownItems.map(row => [row.id, short(row.label) + " · " + coordinates(row)]), "选择需检查的设备点位 (" + filtered.length + ")");
  if (!devices.some(row => row.id === deviceId)) {
    deviceId = "";
  }
  $("devices").value = deviceId;
}

// 设备检查器详情渲染
function detail() {
  const row = data.devices.find(row => row.id === deviceId);
  const container = $("device-detail");
  if (!container) return;

  if (!row) {
    container.replaceChildren(element("p", "请在拓扑图或下拉列表中选取设备，查看其动力传动参数与内部库存。", "muted"));
    return;
  }

  const k = row.kinetic ?? {};
  const inventory = row.items ?? {};

  // 头部卡片
  const cardHeader = element("div", undefined, "device-card-header");
  const titleBox = element("div", undefined, "device-card-title");
  titleBox.append(element("h3", short(row.label)), element("p", row.block || "方块标识未标明"));

  const coordBtn = element("button", coordinates(row) + " ⧉", "coord-btn");
  coordBtn.type = "button";
  coordBtn.title = "点击复制该方块的世界坐标";
  coordBtn.onclick = () => {
    navigator.clipboard?.writeText?.(coordinates(row));
    toast("已复制坐标: " + coordinates(row));
  };
  cardHeader.append(titleBox, coordBtn);

  // 参数网格
  const kvGrid = element("dl", undefined, "kv-grid");
  const items = [
    ["世界坐标", coordinates(row)],
    ["实测转速", f(k.rpm, "RPM")],
    ["理论额定转速", f(k.theoreticalRpm, "RPM")],
    ["网络应力负荷", f(k.networkStressConsumption, "SU")],
    ["网络额定容量", f(k.networkStressCapacity, "SU")],
    ["遥测采样子 Tick", f(row.tick)],
  ];
  for (const [label, val] of items) {
    kvGrid.append(element("dt", label), element("dd", val));
  }

  // 库存卡片
  const stocks = element("div", undefined, "stocks");
  stocks.append(element("div", "点位物料存储", "stocks-title"));
  const counts = new Map();
  for (const slot of inventory.contents ?? []) {
    counts.set(slot.id, (counts.get(slot.id) ?? 0) + slot.count);
  }
  if (inventory.truncated) {
    stocks.append(element("p", "※ 库存数据超过上限，已作局部截断", "muted"));
  }
  if (!counts.size) {
    stocks.append(element("p", inventory.status === "available" ? "观测到库存容器为空" : "未挂载容器或暂无库存读数", "muted"));
  }
  for (const [item, count] of counts) {
    const line = element("div", undefined, "stock");
    line.append(element("span", short(item), "stock-name"), element("span", f(count, "件"), "stock-count"));
    stocks.append(line);
  }

  container.replaceChildren(cardHeader, kvGrid, stocks);
}

// 从最后绘制的节点开始命中测试，保留重叠设备的选择顺序。
function pointAt(x, y) {
  for (let i = plotted.length - 1; i >= 0; i--) {
    const p = plotted[i];
    const dx = p.x - x;
    const dy = p.y - y;
    if (dx * dx + dy * dy < 14 * 14) return p;
  }
}

// 高 DPI Canvas 表面适配
function surface(id) {
  const canvas = $(id);
  if (!canvas) return { context: null, w: 0, h: 0 };
  const rect = canvas.getBoundingClientRect();
  const dpr = Math.min(window.devicePixelRatio || 1, 3);
  canvas.width = Math.max(1, Math.floor(rect.width * dpr));
  canvas.height = Math.max(1, Math.floor(rect.height * dpr));
  const context = canvas.getContext("2d");
  context.scale(dpr, dpr);
  return { context, w: rect.width, h: rect.height };
}

// 自动居中与缩放适配
function fit() {
  const shown = shownDevices;
  const rect = $("graph") ? $("graph").getBoundingClientRect() : { width: 500, height: 300 };
  if (shown.length) {
    const x = shown.map(row => row.position.x);
    const z = shown.map(row => row.position.z);
    camera.x = (Math.min(...x) + Math.max(...x)) / 2;
    camera.z = (Math.min(...z) + Math.max(...z)) / 2;
    const spanX = Math.max(1, Math.max(...x) - Math.min(...x));
    const spanZ = Math.max(1, Math.max(...z) - Math.min(...z));
    camera.scale = Math.max(0.005, Math.min(64, (rect.width - 90) / spanX, (rect.height - 80) / spanZ));
  }
  graph();
}

// 拓扑图主绘制程序
function graph() {
  const { context: c, w, h } = surface("graph");
  if (!c || w === 0 || h === 0) return;

  const shown = shownDevices;
  const X = x => (x - camera.x) * camera.scale + w / 2;
  const Y = z => (z - camera.z) * camera.scale + h / 2;

  // 更新缩放 HUD
  text("zoom-hud", Math.round(camera.scale * 5) + "%");

  // 1. 绘制坐标网格与原点标尺
  const step = camera.scale * 2 ** Math.max(0, Math.ceil(Math.log2(40 / camera.scale)));
  c.strokeStyle = "#e8eef5";
  c.lineWidth = 1;
  c.beginPath();
  for (let x = (X(0) % step + step) % step; x < w; x += step) {
    c.moveTo(x, 0); c.lineTo(x, h);
  }
  for (let y = (Y(0) % step + step) % step; y < h; y += step) {
    c.moveTo(0, y); c.lineTo(w, y);
  }
  c.stroke();

  // 原点坐标轴辅助十字线
  const originX = X(0);
  const originY = Y(0);
  if (originX >= 0 && originX <= w) {
    c.strokeStyle = "#cbd5e1";
    c.lineWidth = 1.25;
    c.beginPath(); c.moveTo(originX, 0); c.lineTo(originX, h); c.stroke();
  }
  if (originY >= 0 && originY <= h) {
    c.strokeStyle = "#cbd5e1";
    c.lineWidth = 1.25;
    c.beginPath(); c.moveTo(0, originY); c.lineTo(w, originY); c.stroke();
  }

  // 2. 计算点位投影坐标与立体重叠错开
  const stacked = new Map();
  plotted = shown.map(row => {
    const key = row.position.x + "/" + row.position.z;
    const offset = stacked.get(key) || 0;
    stacked.set(key, offset + 1);
    return {
      row,
      x: X(row.position.x) + offset * 8,
      y: Y(row.position.z) - offset * 8,
      stackedLevel: offset,
    };
  });
  const indexed = new Map(plotted.map(point => [point.row.id, point]));

  // 3. 绘制动力连接线与边界流向连线
  let edgesCount = 0;
  for (const edge of data.edges ?? []) {
    const a = indexed.get(edge.from);
    const b = indexed.get(edge.to);
    if (!a || !b) continue;
    edgesCount++;
    const isFlow = edge.basis === "meter.depot_to_hopper";

    c.strokeStyle = isFlow ? "#7c3aed" : "#0284c7";
    c.lineWidth = isFlow ? 2 : 1.75;
    if (isFlow) {
      c.setLineDash([5, 3]);
    } else {
      c.setLineDash([]);
    }
    c.beginPath();
    c.moveTo(a.x, a.y);
    c.lineTo(b.x, b.y);
    c.stroke();
    c.setLineDash([]);
  }

  // 4. 绘制立体重叠指示虚线
  for (const point of plotted) {
    if (point.stackedLevel > 0) {
      const baseX = X(point.row.position.x);
      const baseY = Y(point.row.position.z);
      c.strokeStyle = "#64748b";
      c.lineWidth = 1;
      c.setLineDash([2, 2]);
      c.beginPath();
      c.moveTo(baseX, baseY);
      c.lineTo(point.x, point.y);
      c.stroke();
      c.setLineDash([]);
    }
  }

  // 5. 绘制设备节点
  for (const { row, x, y } of plotted) {
    const active = row.id === deviceId;
    const isHovered = hoveredPoint && hoveredPoint.row.id === row.id;
    const isOverstressed = row.kinetic?.overstressed;

    // 选中/悬浮光环
    if (active || isHovered) {
      c.beginPath();
      c.arc(x, y, 13, 0, Math.PI * 2);
      c.fillStyle = active ? "rgba(2, 132, 199, 0.16)" : "rgba(100, 116, 139, 0.14)";
      c.fill();
      c.strokeStyle = active ? "#0284c7" : "#94a3b8";
      c.lineWidth = 1.5;
      c.stroke();
    }

    // 核心节点形状
    c.fillStyle = isOverstressed ? "#d97706" : active ? "#0284c7" : "#0369a1";
    c.beginPath();
    c.arc(x, y, 5, 0, Math.PI * 2);
    c.fill();
    c.strokeStyle = "#ffffff";
    c.lineWidth = 1.75;
    c.stroke();
  }

  // 6. 避让文本标注
  c.font = '500 13px "Segoe UI Variable Text", "Segoe UI", "Microsoft YaHei UI", sans-serif';
  const boxes = [];
  const overlaps = (a, b) => a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;
  const priority = shown.length >= 24
    ? plotted.filter(p => p.row.id === deviceId)
    : [...plotted].sort((a, b) => Number(b.row.id === deviceId) - Number(a.row.id === deviceId));

  for (const { row, x, y } of priority) {
    const active = row.id === deviceId;
    const label = short(row.label);
    const width = c.measureText(label).width + 12;
    const offsets = [[10, -24], [10, 8], [-width - 10, -24], [-width - 10, 8]];
    const slot = offsets.map(([dx, dy]) => ({ x: x + dx, y: y + dy, w: width, h: 22 }))
      .find(box => box.x > 4 && box.x + width < w - 4 && box.y > 4 && box.y + box.h < h - 4 &&
        !boxes.some(other => overlaps(other, box)) &&
        !plotted.some(p => overlaps(box, { x: p.x - 6, y: p.y - 6, w: 12, h: 12 })));
    if (!slot) continue;
    boxes.push(slot);

    // 文本微背景
    c.fillStyle = "rgba(255, 255, 255, 0.94)";
    c.fillRect(slot.x, slot.y, slot.w, slot.h);
    c.strokeStyle = active ? "#0284c7" : "#cbd5e1";
    c.lineWidth = 1;
    c.strokeRect(slot.x, slot.y, slot.w, slot.h);

    c.fillStyle = active ? "#0369a1" : "#0f172a";
    c.fillText(label, slot.x + 6, slot.y + 15);
  }

  // 状态与指示
  const emptyEl = $("graph-empty");
  if (emptyEl) {
    emptyEl.hidden = shown.length !== 0;
    if (data.status === "unauthorized") {
      text("graph-empty-title", "访问未授权");
      text("graph-empty-desc", "无法获取拓扑数据，请核对 mcBridge 客户端的只读访问凭据 (Token/Key)。");
    } else if (data.status === "connecting") {
      text("graph-empty-title", "正在连接遥测服务");
      text("graph-empty-desc", "正在尝试连接 Minecraft 采集端，请稍候并保持服务正常运行。");
    } else if (data.status === "offline") {
      text("graph-empty-title", "遥测网关离线");
      text("graph-empty-desc", "无法连接到本地 Minecraft 采集端，请检查服务端与 mcBridge 是否开启。");
    } else {
      text("graph-empty-title", "当前无观测点位");
      text("graph-empty-desc", "服务在线但在当前维度未观测到设备点位，请检查监控区域配置或切换维度。");
    }
  }
  text("topology-count", shown.length ? shown.length + " 个观测点位 · " + edgesCount + " 条传动拓扑连线" : "");
}

// 历史趋势图绘制程序
function chart() {
  const { context: c, w, h } = surface("chart");
  if (!c || w === 0 || h === 0) return;

  const points = curve.filter(point => Number.isFinite(point[1]));
  const emptyEl = $("trend-empty");
  if (emptyEl) emptyEl.hidden = points.length > 0;

  if (!points.length || w < 90) {
    text("chart-cur-val", "—");
    text("chart-max-val", "—");
    text("chart-min-val", "—");
    return;
  }

  const values = points.map(p => p[1]);
  const min = Math.min(...values);
  const max = Math.max(...values);
  const current = values[values.length - 1];

  text("chart-cur-val", f(current));
  text("chart-max-val", f(max));
  text("chart-min-val", f(min));

  const padding = Math.max((max - min) / 6, Math.abs(min) * 0.05, 1);
  const start = points[0][0];
  const span = Math.max(points.at(-1)[0] - start, 1000);

  const X = t => 68 + (t - start) * (w - 88) / span;
  const Y = v => 14 + (max + padding - v) * (h - 46) / (max - min + 2 * padding);

  // 1. 水平刻度线
  c.font = '12.5px "Segoe UI Variable Text", "Segoe UI", "Microsoft YaHei UI", sans-serif';
  c.fillStyle = "#475569";
  c.strokeStyle = "#e2e8f0";
  c.lineWidth = 1;

  for (let i = 0; i < 4; i++) {
    const val = min - padding + (max - min + 2 * padding) * i / 3;
    const y = Y(val);
    c.beginPath();
    c.moveTo(68, y);
    c.lineTo(w - 20, y);
    c.stroke();
    c.fillText(f(val), 8, y + 4);
  }

  // 2. 时间范围标尺
  c.fillText(clock.format(start), 68, h - 8);
  if (points.length > 1) {
    c.textAlign = "right";
    c.fillText(clock.format(points.at(-1)[0]), w - 20, h - 8);
    c.textAlign = "left";
  }

  const gapMs = (data.intervalSeconds ?? 5) * 3000;
  const segments = [];
  let segment = [];
  let lastTime = null;
  for (const [time, val] of curve) {
    if (!Number.isFinite(time) || !Number.isFinite(val)) {
      if (segment.length) {
        segments.push(segment);
        segment = [];
      }
      lastTime = null;
      continue;
    }
    if (lastTime !== null && time - lastTime > gapMs) {
      segments.push(segment);
      segment = [];
    }
    segment.push([time, val]);
    lastTime = time;
  }
  if (segment.length) segments.push(segment);

  // 3. 填充半透明渐变区域
  const grad = c.createLinearGradient(0, 0, 0, h);
  grad.addColorStop(0, "rgba(2, 132, 199, 0.16)");
  grad.addColorStop(1, "rgba(2, 132, 199, 0.0)");

  c.fillStyle = grad;
  for (const seg of segments) {
    if (seg.length < 2) continue;
    c.beginPath();
    c.moveTo(X(seg[0][0]), Y(seg[0][1]));
    for (let i = 1; i < seg.length; i++) {
      c.lineTo(X(seg[i][0]), Y(seg[i][1]));
    }
    c.lineTo(X(seg.at(-1)[0]), h - 32);
    c.lineTo(X(seg[0][0]), h - 32);
    c.closePath();
    c.fill();
  }

  // 4. 绘制折线曲线
  c.strokeStyle = "#0284c7";
  c.lineWidth = 2.25;
  c.beginPath();
  for (const seg of segments) {
    c.moveTo(X(seg[0][0]), Y(seg[0][1]));
    for (let i = 1; i < seg.length; i++) {
      c.lineTo(X(seg[i][0]), Y(seg[i][1]));
    }
  }
  c.stroke();

  // 5. 重点绘制最新点指示
  const lastPoint = points.at(-1);
  c.fillStyle = "#ffffff";
  c.beginPath();
  c.arc(X(lastPoint[0]), Y(lastPoint[1]), 4, 0, Math.PI * 2);
  c.fill();
  c.strokeStyle = "#0284c7";
  c.lineWidth = 2;
  c.stroke();
}

// 异步拉取指标历史样本
async function trend() {
  const selected = $("series") ? $("series").value : "";
  const request = ++trendRequest;
  if (!selected) {
    curve = [];
    chart();
    return;
  }

  try {
    const range = Number($("range").value);
    const query = new URLSearchParams({
      series: selected,
      limit: "720",
      since: range ? String(Date.now() - range) : "0",
    });
    const response = await fetch("/api/history?" + query);
    if (!response.ok) throw new Error("History unavailable");
    const result = await response.json();
    if (request !== trendRequest) return;
    curve = result.series?.[0]?.points ?? [];
  } catch {
    if (request !== trendRequest) return;
    curve = [];
  }
  chart();
}

// 轮询刷新全局遥测总览
async function refresh() {
  if (polling) return;
  polling = true;
  const refreshBtn = $("refresh");
  if (refreshBtn) refreshBtn.classList.add("spinning");

  try {
    const response = await fetch("/api/overview");
    if (!response.ok) throw new Error("Overview unavailable");
    render(await response.json());
  } catch {
    render({
      status: "offline",
      devices: [],
      networks: [],
      meters: [],
      monitors: [],
      series: [],
      alerts: [{ kind: "connection", message: "无法读取本地 Minecraft Bridge 采集服务。请确认后台进程与游戏已运行。" }],
    });
  } finally {
    polling = false;
    if (refreshBtn) refreshBtn.classList.remove("spinning");
  }
  await trend();
}

// 事件监听与交互绑定
if ($("refresh")) $("refresh").onclick = refresh;
if ($("series")) $("series").onchange = trend;
if ($("range")) $("range").onchange = trend;

if ($("dimension")) {
  $("dimension").onchange = () => {
    networkId = "";
    render(data);
  };
}

if ($("clear-network-filter")) {
  $("clear-network-filter").onclick = () => {
    networkId = "";
    render(data);
    fit();
  };
}

if ($("device-search")) {
  $("device-search").oninput = event => {
    deviceSearchQuery = event.target.value;
    updateDeviceDropdown();
  };
}

if ($("devices")) {
  $("devices").onchange = () => {
    deviceId = $("devices").value;
    detail();
    graph();
  };
}

if ($("fit")) $("fit").onclick = fit;

function zoom(by, focalX, focalZ) {
  const oldScale = camera.scale;
  camera.scale = Math.min(180, Math.max(0.005, camera.scale * by));
  if (focalX !== undefined && focalZ !== undefined) {
    camera.x = focalX - (focalX - camera.x) * (oldScale / camera.scale);
    camera.z = focalZ - (focalZ - camera.z) * (oldScale / camera.scale);
  }
  graph();
}

if ($("zoom-in")) $("zoom-in").onclick = () => zoom(1.25);
if ($("zoom-out")) $("zoom-out").onclick = () => zoom(0.8);

const canvas = $("graph");
if (canvas) {
  canvas.addEventListener("wheel", event => {
    event.preventDefault();
    const rect = canvas.getBoundingClientRect();
    const mouseX = event.clientX - rect.left;
    const mouseY = event.clientY - rect.top;
    const worldX = (mouseX - rect.width / 2) / camera.scale + camera.x;
    const worldZ = (mouseY - rect.height / 2) / camera.scale + camera.z;
    zoom(event.deltaY < 0 ? 1.15 : 0.87, worldX, worldZ);
  }, { passive: false });

  let drag;
  canvas.onpointerdown = event => {
    drag = { x: event.clientX, y: event.clientY, cx: camera.x, cz: camera.z, moved: false };
    canvas.setPointerCapture(event.pointerId);
  };

  canvas.onpointermove = event => {
    const rect = canvas.getBoundingClientRect();
    const mouseX = event.clientX - rect.left;
    const mouseY = event.clientY - rect.top;

    if (drag) {
      const dx = event.clientX - drag.x;
      const dy = event.clientY - drag.y;
      if (!drag.moved && Math.hypot(dx, dy) < 4) return;
      drag.moved = true;
      canvas.classList.add("drag");
      camera.x = drag.cx - dx / camera.scale;
      camera.z = drag.cz - dy / camera.scale;
      graph();
      return;
    }

    // 悬浮检测与浮层提示
    const point = pointAt(mouseX, mouseY);
    const tooltip = $("graph-tooltip");

    if (point) {
      const changed = hoveredPoint?.row !== point.row;
      hoveredPoint = point;
      canvas.style.cursor = "pointer";
      if (tooltip) {
        if (changed) {
          const k = point.row.kinetic ?? {};
          const strong = document.createElement("strong");
          strong.textContent = short(point.row.label);
          const small = document.createElement("small");
          small.textContent = coordinates(point.row) + (Number.isFinite(k.rpm) ? " · " + f(k.rpm, "RPM") : "");
          tooltip.replaceChildren(strong, small);
        }
        tooltip.style.left = Math.min(rect.width - 140, Math.max(10, mouseX + 12)) + "px";
        tooltip.style.top = Math.min(rect.height - 50, Math.max(10, mouseY + 12)) + "px";
        tooltip.hidden = false;
      }
      if (changed) graph();
    } else {
      if (hoveredPoint) {
        hoveredPoint = null;
        if (tooltip) tooltip.hidden = true;
        canvas.style.cursor = "grab";
        graph();
      }
    }
  };

  canvas.onpointerup = event => {
    if (drag && !drag.moved) {
      const rect = canvas.getBoundingClientRect();
      const point = pointAt(event.clientX - rect.left, event.clientY - rect.top);
      if (point) {
        deviceId = point.row.id;
        updateDeviceDropdown();
        detail();
        graph();
      }
    }
    drag = undefined;
    canvas.classList.remove("drag");
  };

  canvas.onpointercancel = () => {
    drag = undefined;
    canvas.classList.remove("drag");
  };
}

if ($("graph-frame")) new ResizeObserver(graph).observe($("graph-frame"));
if ($("chart")) new ResizeObserver(chart).observe($("chart").parentElement);

// 初始化并启动周期采样定时器
refresh();
setInterval(refresh, 3000);
