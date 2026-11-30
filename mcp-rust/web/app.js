"use strict";

const $ = id => document.getElementById(id);
const number = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 1 });
const clock = new Intl.DateTimeFormat("zh-CN", { timeStyle: "medium" });
const f = (value, unit = "") => Number.isFinite(value) ? number.format(value) + (unit ? " " + unit : "") : "—";
const text = (id, value) => { $(id).textContent = value; };
const short = value => String(value ?? "").replace(/^minecraft:|^create:/, "");
const element = (tag, value, css) => {
  const node = document.createElement(tag);
  if (value !== undefined) node.textContent = value;
  if (css) node.className = css;
  return node;
};
const alertNames = {
  connection: "连接状态", monitor_unavailable: "监控接口暂不可用", monitor_read_failed: "区域采集失败",
  history_gap: "历史样本有缺口", source_gap: "源端报告采样缺口", device_unavailable: "设备暂不可用",
  meter_unavailable: "计量器暂不可用", overstress: "动力网络过载", drive_stopped: "动力设备停转",
  history_unavailable: "本地历史写入失败",
};

let data = { devices: [], networks: [], edges: [], meters: [], series: [] };
let deviceId = "";
let networkId = "";
let layout = "";
let plotted = [];
let curve = [];
let trendRequest = 0;
let polling = false;
const camera = { x: 0, z: 0, scale: 20 };

function list(id, rows, empty, make) {
  $(id).replaceChildren(...(rows.length ? rows.map(make) : [element("p", empty, "muted")]));
}

function options(id, rows, placeholder) {
  const select = $(id);
  const signature = JSON.stringify([rows, placeholder]);
  if (select.dataset.options === signature) return;
  select.dataset.options = signature;
  const prior = select.value;
  select.replaceChildren();
  if (placeholder) select.add(new Option(placeholder, ""));
  for (const [key, label] of rows) select.add(new Option(label, key));
  if ([...select.options].some(option => option.value === prior)) select.value = prior;
}

function pair(tag, title, detail, css) {
  const node = element(tag, undefined, css);
  node.append(element("strong", title), element("small", detail));
  return node;
}

function render(result) {
  data = { devices: [], networks: [], edges: [], meters: [], monitors: [], series: [], alerts: [], ...result };
  const { status, devices, networks, meters, monitors, timestamp } = data;
  const online = status === "online";
  $("connection-light").className = online ? "lamp online" : status === "connecting" ? "lamp" : "lamp offline";
  text("connection-text", online ? "Minecraft 已连接" : status === "unauthorized" ? "凭据未授权" : status === "connecting" ? "正在连接" : "Minecraft 离线");
  text("sample-time", timestamp ? clock.format(timestamp) : "等待采样");
  text("cadence", data.intervalSeconds ? "轮询 " + data.intervalSeconds + " s" : "本地采集");
  text("game-version", [data.minecraft?.version, data.minecraft?.loader].filter(Boolean).join(" · "));
  text("scope", online ? (devices.length ? "实时设备、动力和边界计量" : "等待区域监控或配置点位的样本") : "等待 Minecraft Bridge 响应");
  text("device-count", online ? f(devices.length) : "—");
  text("monitor-count", online ? f(monitors.length) : "—");
  text("network-count", online ? f(networks.length) : "—");
  const shown = networks.some(row => row.id === networkId) ? networks.filter(row => row.id === networkId) : networks;
  const sum = key => {
    const values = shown.map(row => row[key]).filter(Number.isFinite);
    return values.length ? values.reduce((total, value) => total + value, 0) : null;
  };
  text("stress", f(sum("stressSU"), "SU"));
  text("capacity", sum("capacitySU") === null ? "容量未观测" : "观测容量 " + f(sum("capacitySU"), "SU"));
  const speed = devices.map(row => row.kinetic?.rpm).filter(Number.isFinite);
  text("rpm", f(speed.length ? Math.max(...speed.map(Math.abs)) : null, "RPM"));
  const rates = meters.filter(row => Number.isFinite(row.perMinute));
  text("throughput", rates.length === 1 ? f(rates[0].perMinute, "件/分") : rates.length > 1 ? f(rates.length, "路") : "—");
  text("meter-caption", rates.length === 1 ? short(rates[0].itemId) + " · 已观测边界" : rates.length ? "各边界单独计量" : "需要已配置的计量器");
  list("monitor-list", monitors, "没有已授权的区域监控", row =>
    pair("div", row.name || row.monitorId, short(row.dimension) + (row.paused ? " · 已暂停" : ""), "list-item"));
  list("network-list", networks, "没有动力网络样本", row => {
    const button = pair("button", "网络 " + String(row.networkId).slice(-8), f(row.stressSU, "SU") + " · " + row.members.length + " 观测点");
    button.type = "button";
    button.setAttribute("aria-pressed", String(row.id === networkId));
    button.onclick = () => {
      networkId = networkId === row.id ? "" : row.id;
      if (networkId) $("dimension").value = row.dimension;
      render(data);
      fit();
    };
    return button;
  });
  const dims = [...new Set(devices.map(row => row.dimension))];
  options("dimension", dims.map(id => [id, short(id)]), dims.length ? "" : "暂无维度");
  options("devices", devices.map(row => [row.id, short(row.label) + " · " + coordinates(row)]), "选择设备");
  if (!devices.some(row => row.id === deviceId)) deviceId = "";
  $("devices").value = deviceId;
  options("series", data.series.map(row => [row.id, short(row.label)]), data.series.length ? "" : "暂无指标");
  detail();
  text("alert-count", data.alerts.length);
  list("alerts", data.alerts, online ? "当前没有已报告异常" : "等待连接", row =>
    pair("div", alertNames[row.kind] ?? row.kind, row.message || row.status || row.device || row.monitorId || "",
      "alert " + (["overstress", "connection"].includes(row.kind) ? "danger" : "warning")));
  list("meters", meters, "暂无计量器读数", row => pair("div", short(row.itemId) + " · " + f(row.count, "件"),
    f(row.perMinute, "件/分") + " · " + (row.coverage === "partial_boundary_only" ? "Depot → 漏斗" : row.coverage || "覆盖状态未知"), "alert"));
  const shownLayout = visible().map(row => row.id).join("|");
  if (shownLayout === layout) graph();
  else { layout = shownLayout; fit(); }
}

function coordinates({ position: { x, y, z } }) { return [x, y, z].join(" / "); }

function detail() {
  const row = data.devices.find(row => row.id === deviceId);
  if (!row) {
    $("device-detail").replaceChildren(element("p", "选择拓扑中的设备，查看状态与库存。", "muted"));
    return;
  }
  const k = row.kinetic ?? {};
  const inventory = row.items ?? {};
  const values = element("dl", undefined, "kv");
  for (const [label, value] of [
    ["位置", coordinates(row)], ["实际转速", f(k.rpm, "RPM")], ["理论转速", f(k.theoreticalRpm, "RPM")],
    ["网络应力", f(k.networkStressConsumption, "SU")], ["网络容量", f(k.networkStressCapacity, "SU")], ["采样 Tick", f(row.tick)],
  ]) values.append(element("dt", label), element("dd", value));
  const stocks = element("div", undefined, "stocks");
  const counts = new Map();
  for (const slot of inventory.contents ?? []) counts.set(slot.id, (counts.get(slot.id) ?? 0) + slot.count);
  if (inventory.truncated) stocks.append(element("p", "库存列表为部分样本", "muted"));
  if (!counts.size) stocks.append(element("p", inventory.status === "available" ? "观测库存为空" : "暂无库存读数", "muted"));
  for (const [item, count] of counts) {
    const line = element("div", undefined, "stock");
    line.append(element("span", short(item)), element("strong", f(count)));
    stocks.append(line);
  }
  $("device-detail").replaceChildren(element("h3", short(row.label)), element("p", row.block, "muted"), values, stocks);
}

function visible() {
  const network = data.networks.find(row => row.id === networkId);
  return data.devices.filter(row => row.dimension === $("dimension").value && (!network || network.members.includes(row.id)));
}

function surface(id) {
  const canvas = $(id);
  const rect = canvas.getBoundingClientRect();
  const scale = Math.min(window.devicePixelRatio || 1, 2);
  canvas.width = Math.max(1, rect.width * scale);
  canvas.height = Math.max(1, rect.height * scale);
  const context = canvas.getContext("2d");
  context.scale(scale, scale);
  return { context, w: rect.width, h: rect.height };
}

function fit() {
  const shown = visible();
  const rect = $("graph").getBoundingClientRect();
  if (shown.length) {
    const x = shown.map(row => row.position.x);
    const z = shown.map(row => row.position.z);
    camera.x = (Math.min(...x) + Math.max(...x)) / 2;
    camera.z = (Math.min(...z) + Math.max(...z)) / 2;
    camera.scale = Math.max(.001, Math.min(72, (rect.width - 86) / Math.max(1, Math.max(...x) - Math.min(...x)),
      (rect.height - 70) / Math.max(1, Math.max(...z) - Math.min(...z))));
  }
  graph();
}

function graph() {
  const { context: c, w, h } = surface("graph");
  const shown = visible();
  const X = x => (x - camera.x) * camera.scale + w / 2;
  const Y = z => (z - camera.z) * camera.scale + h / 2;
  const step = camera.scale * 2 ** Math.max(0, Math.ceil(Math.log2(30 / camera.scale)));
  c.strokeStyle = "#243142";
  c.lineWidth = 1;
  c.beginPath();
  for (let x = (X(0) % step + step) % step; x < w; x += step) { c.moveTo(x, 0); c.lineTo(x, h); }
  for (let y = (Y(0) % step + step) % step; y < h; y += step) { c.moveTo(0, y); c.lineTo(w, y); }
  c.stroke();
  const stacked = new Map();
  plotted = shown.map(row => {
    const key = row.position.x + "/" + row.position.z;
    const offset = stacked.get(key) || 0;
    stacked.set(key, offset + 1);
    return { row, x: X(row.position.x) + offset * 9, y: Y(row.position.z) - offset * 9 };
  });
  const indexed = new Map(plotted.map(point => [point.row.id, point]));
  let edges = 0;
  for (const edge of data.edges ?? []) {
    const a = indexed.get(edge.from);
    const b = indexed.get(edge.to);
    if (!a || !b) continue;
    edges++;
    c.strokeStyle = edge.basis === "meter.depot_to_hopper" ? "#a6a1c4" : "#7dadd9";
    c.lineWidth = 1.5;
    c.beginPath();
    c.moveTo(a.x, a.y);
    c.lineTo(b.x, b.y);
    c.stroke();
  }
  c.font = '11px "Cascadia Mono", monospace';
  for (const { row, x, y } of plotted) {
    const active = row.id === deviceId;
    c.fillStyle = row.kinetic?.overstressed ? "#e59e79" : active ? "#cbe4fb" : "#668fb6";
    c.fillRect(x - 4, y - 4, 8, 8);
    c.strokeStyle = "#9eb7d0";
    c.strokeRect(x - 4, y - 4, 8, 8);
  }
  const boxes = [];
  const overlaps = (a, b) => a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;
  const priority = [...plotted].sort((a, b) => Number(b.row.id === deviceId) - Number(a.row.id === deviceId));
  for (const { row, x, y } of priority) {
    const active = row.id === deviceId;
    if (!active && shown.length >= 19) continue;
    const label = short(row.label);
    const width = c.measureText(label).width + 4;
    const offsets = [[8, -18], [8, 6], [-width - 8, -18], [-width - 8, 6]];
    const slot = offsets.map(([dx, dy]) => ({ x: x + dx, y: y + dy, w: width, h: 14 }))
      .find(box => box.x > 1 && box.x + width < w && box.y > 1 && box.y + box.h < h &&
        !boxes.some(other => overlaps(other, box)) &&
        !plotted.some(point => overlaps(box, { x: point.x - 4, y: point.y - 4, w: 8, h: 8 })));
    if (!slot) continue;
    boxes.push(slot);
    c.fillStyle = active ? "#e6edf5" : "#a9bad0";
    c.fillText(label, slot.x + 2, slot.y + 11);
  }
  $("graph-empty").hidden = shown.length !== 0;
  text("topology-count", shown.length ? shown.length + " 点位 / " + edges + " 连线" : "");
}

function chart() {
  const { context: c, w, h } = surface("chart");
  const points = curve.filter(point => Number.isFinite(point[1]));
  $("trend-empty").hidden = points.length > 0;
  if (!points.length || w < 90) return;
  const min = Math.min(...points.map(point => point[1]));
  const max = Math.max(...points.map(point => point[1]));
  const padding = Math.max((max - min) / 6, Math.abs(min) * .03, 1);
  const start = points[0][0];
  const span = Math.max(points.at(-1)[0] - start, 1000);
  const X = t => 68 + (t - start) * (w - 87) / span;
  const Y = v => 12 + (max + padding - v) * (h - 37) / (max - min + 2 * padding);
  c.font = '10px "Cascadia Mono", monospace';
  c.fillStyle = "#9caec4";
  c.strokeStyle = "#29384a";
  for (let i = 0; i < 4; i++) {
    const value = min - padding + (max - min + 2 * padding) * i / 3;
    c.beginPath();
    c.moveTo(68, Y(value));
    c.lineTo(w - 19, Y(value));
    c.stroke();
    c.fillText(f(value), 8, Y(value) + 3);
  }
  c.fillText(clock.format(start), 68, h - 8);
  if (points.length > 1) c.fillText(clock.format(points.at(-1)[0]), w - 74, h - 8);
  c.strokeStyle = "#9bc6ef";
  c.fillStyle = "#a6c9ec";
  c.lineWidth = 1.8;
  c.beginPath();
  let last = null;
  for (const [time, value] of curve) {
    if (!Number.isFinite(value)) { last = null; continue; }
    if (last === null || time - last > (data.intervalSeconds ?? 5) * 3000) c.moveTo(X(time), Y(value));
    else c.lineTo(X(time), Y(value));
    last = time;
  }
  c.stroke();
  c.fillRect(X(points.at(-1)[0]) - 2, Y(points.at(-1)[1]) - 2, 4, 4);
}

async function trend() {
  const selected = $("series").value;
  const request = ++trendRequest;
  if (!selected) { curve = []; chart(); return; }
  try {
    const range = Number($("range").value);
    const query = new URLSearchParams({ series: selected, limit: 720, since: range ? Date.now() - range : 0 });
    const response = await fetch("/api/history?" + query);
    if (!response.ok) throw Error("History unavailable");
    const result = await response.json();
    if (request !== trendRequest) return;
    curve = result.series?.[0]?.points ?? [];
  } catch {
    if (request !== trendRequest) return;
    curve = [];
  }
  chart();
}

async function refresh() {
  if (polling) return;
  polling = true;
  try {
    const response = await fetch("/api/overview");
    if (!response.ok) throw Error("Overview unavailable");
    render(await response.json());
  } catch {
    render({ status: "offline", alerts: [{ kind: "connection", message: "无法读取本地采集服务。" }] });
  } finally {
    polling = false;
  }
  await trend();
}

$("refresh").onclick = refresh;
$("series").onchange = trend;
$("range").onchange = trend;
$("dimension").onchange = () => { networkId = ""; render(data); };
$("devices").onchange = () => { deviceId = $("devices").value; detail(); graph(); };
$("fit").onclick = fit;
function zoom(by) { camera.scale = Math.min(150, Math.max(.001, camera.scale * by)); graph(); }
$("zoom-in").onclick = () => zoom(1.25);
$("zoom-out").onclick = () => zoom(.8);
const canvas = $("graph");
canvas.addEventListener("wheel", event => { event.preventDefault(); zoom(event.deltaY < 0 ? 1.12 : .89); }, { passive: false });
let drag;
canvas.onpointerdown = event => {
  drag = { x: event.clientX, y: event.clientY, cx: camera.x, cz: camera.z, moved: false };
  canvas.setPointerCapture(event.pointerId);
};
canvas.onpointermove = event => {
  if (!drag) return;
  const dx = event.clientX - drag.x;
  const dy = event.clientY - drag.y;
  if (!drag.moved && Math.hypot(dx, dy) < 4) return;
  drag.moved = true;
  canvas.classList.add("drag");
  camera.x = drag.cx - dx / camera.scale;
  camera.z = drag.cz - dy / camera.scale;
  graph();
};
canvas.onpointerup = event => {
  if (drag && !drag.moved) {
    const rect = canvas.getBoundingClientRect();
    const point = [...plotted].reverse().find(row => Math.hypot(row.x - event.clientX + rect.left, row.y - event.clientY + rect.top) < 11);
    if (point) {
      deviceId = point.row.id;
      $("devices").value = deviceId;
      detail();
      graph();
    }
  }
  drag = undefined;
  canvas.classList.remove("drag");
};
canvas.onpointercancel = () => { drag = undefined; canvas.classList.remove("drag"); };
new ResizeObserver(graph).observe($("graph-frame"));
new ResizeObserver(chart).observe($("chart").parentElement);
refresh();
setInterval(refresh, 3000);
