#!/usr/bin/env node
// npm run dev 前置检查：开着 VPN 时确保局域网访问电视的规则还在。
//
// 背景：Cisco VPN 会抢占局域网网段的路由，并用 nftables ciscovpn 链 drop 局域网流量；
// 重启电脑后策略路由和 nft 放行规则都会丢。这里做窄放行、幂等恢复：
//   1) 策略路由：局域网网段走物理网卡（table 100）
//   2) nft：只放行 电视→本机 4173（曲谱服务）和 本机→电视 5555（ADB）
// 没开 VPN / 没有权限时只提示，不阻塞 npm run dev。
//
// 可选环境变量：
//   MUSICSHEET_TV_IP=192.168.31.224   电视 IP 变了可覆盖（也认 TV_IP）

import { execFileSync } from 'node:child_process';
import net from 'node:net';

const TV_IP = process.env.MUSICSHEET_TV_IP || process.env.TV_IP || '192.168.31.224';
const DEV_PORT = 4173;
const ADB_PORT = 5555;
const TABLE_ID = 100;
const RULE_PRIORITY = 100;
const TAG = '[vpn-guard]';

const isRoot = typeof process.getuid === 'function' && process.getuid() === 0;

function run(cmd, args, { allowFail = false } = {}) {
  try {
    return execFileSync(cmd, args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], timeout: 5000 });
  } catch (e) {
    if (allowFail) return null;
    throw e;
  }
}

/** 以 root 执行（已是 root 直接跑；否则免密 sudo -n，不弹交互提示）。 */
function root(args, opts = {}) {
  return isRoot ? run(args[0], args.slice(1), opts) : run('sudo', ['-n', ...args], opts);
}

const norm = (s) => (s || '').replace(/\s+/g, ' ').trim();

/** 找到当前的局域网物理网卡 / 本机 IP / 前缀。 */
function getLanInfo() {
  const out = run('ip', ['-4', '-o', 'addr', 'show', 'scope', 'global'], { allowFail: true }) || '';
  const rows = [];
  for (const line of out.split('\n')) {
    const m = line.match(/^\d+:\s+(\S+)\s+inet\s+(\d+\.\d+\.\d+\.\d+)\/(\d+)/);
    if (!m) continue;
    const [, iface, ip, prefix] = m;
    if (/^(lo|docker|br-|veth|virbr|tun|tap|wg|utun|cscotun|ppp)/.test(iface)) continue;
    rows.push({ iface, ip, prefix: Number(prefix) });
  }
  return rows.find((r) => /^(wl|en|eth)/.test(r.iface)) || rows[0] || null;
}

function subnetOf(ip, prefix) {
  const parts = ip.split('.').map(Number);
  let val = ((parts[0] << 24) | (parts[1] << 16) | (parts[2] << 8) | parts[3]) >>> 0;
  const mask = prefix === 0 ? 0 : (0xffffffff << (32 - prefix)) >>> 0;
  val = (val & mask) >>> 0;
  return `${(val >>> 24) & 255}.${(val >>> 16) & 255}.${(val >>> 8) & 255}.${val & 255}/${prefix}`;
}

function vpnInterfaces() {
  const out = run('ip', ['-o', 'link', 'show'], { allowFail: true }) || '';
  const names = [...out.matchAll(/^\d+:\s+([^:@\s]+)(?:@\S+)?:/gm)].map((m) => m[1]);
  return names.filter((n) => /^(cscotun\d*|tun\d*|tap\d*|wg\d*|utun\d*|ppp\d*|tailscale\d*)$/.test(n));
}

/** 判断 nft 规则存在且在 jump ciscovpn 之前（否则会被 drop）。 */
function nftRuleActive(chainText, ruleText) {
  const lines = (chainText || '').split('\n').map((l) => norm(l));
  const ruleIdx = lines.findIndex((l) => l.includes(ruleText));
  if (ruleIdx < 0) return false;
  const jumpIdx = lines.findIndex((l) => l.includes('jump ciscovpn'));
  return jumpIdx < 0 || ruleIdx < jumpIdx;
}

function printManual(lan, subnet) {
  const iface = lan?.iface || 'wlo1';
  const ip = lan?.ip || '192.168.31.171';
  const net = subnet || '192.168.31.0/24';
  console.log(`${TAG} 手动执行以下命令恢复：`);
  console.log(`  sudo ip route replace ${net} dev ${iface} src ${ip} table ${TABLE_ID}`);
  console.log(`  sudo ip rule add to ${net} table ${TABLE_ID} priority ${RULE_PRIORITY}`);
  console.log(`  sudo nft insert rule ip filter INPUT ip saddr ${TV_IP} ip daddr ${ip} tcp dport ${DEV_PORT} accept`);
  console.log(`  sudo nft insert rule ip filter OUTPUT ip daddr ${TV_IP} tcp dport ${ADB_PORT} accept`);
}

function probeTcp(host, port, timeoutMs = 900) {
  return new Promise((resolve) => {
    const sock = net.connect({ host, port });
    let done = false;
    const finish = (ok) => {
      if (done) return;
      done = true;
      sock.destroy();
      resolve(ok);
    };
    sock.setTimeout(timeoutMs, () => finish(false));
    sock.once('connect', () => finish(true));
    sock.once('error', () => finish(false));
  });
}

async function main() {
  if (process.platform !== 'linux') return;

  const vpns = vpnInterfaces();
  if (vpns.length === 0) {
    console.log(`${TAG} 未检测到 VPN 隧道，跳过局域网规则检查`);
    return;
  }

  const lan = getLanInfo();
  if (!lan) {
    console.log(`${TAG} 未找到局域网物理网卡，跳过`);
    return;
  }
  const subnet = subnetOf(lan.ip, lan.prefix);
  console.log(`${TAG} 检测到 VPN (${vpns.join(', ')})，局域网 ${subnet} via ${lan.iface} (${lan.ip})，电视 ${TV_IP}`);

  const canRoot = isRoot || run('sudo', ['-n', 'true'], { allowFail: true }) !== null;
  if (!canRoot) {
    console.log(`${TAG} 无免密 sudo，无法自动配置`);
    printManual(lan, subnet);
    return;
  }
  if (!run('which', ['nft'], { allowFail: true })) {
    console.log(`${TAG} 未找到 nft 命令，无法自动配置`);
    printManual(lan, subnet);
    return;
  }

  let failed = false;

  // 1) 策略路由：局域网走物理网卡
  const routeShow = run('ip', ['route', 'show', 'table', String(TABLE_ID)], { allowFail: true }) || '';
  const routeOkBefore = routeShow.split('\n').some((l) => norm(l).includes(`dev ${lan.iface}`) && norm(l).includes(`src ${lan.ip}`));
  if (routeOkBefore) {
    console.log(`${TAG} = 策略路由已存在（table ${TABLE_ID} via ${lan.iface}）`);
  } else {
    const r = root(['ip', 'route', 'replace', subnet, 'dev', lan.iface, 'src', lan.ip, 'table', String(TABLE_ID)], { allowFail: true });
    if (r === null) {
      console.log(`${TAG} ! 添加策略路由失败`);
      failed = true;
    } else {
      console.log(`${TAG} + 已添加策略路由（table ${TABLE_ID} via ${lan.iface}）`);
    }
  }

  const ruleShow = run('ip', ['rule', 'show'], { allowFail: true }) || '';
  const ruleWant = `to ${subnet} lookup ${TABLE_ID}`;
  const ruleOkBefore = ruleShow.split('\n').some((l) => norm(l).includes(ruleWant));
  if (ruleOkBefore) {
    console.log(`${TAG} = 策略规则已存在（${ruleWant}）`);
  } else {
    const r = root(['ip', 'rule', 'add', 'to', subnet, 'table', String(TABLE_ID), 'priority', String(RULE_PRIORITY)], { allowFail: true });
    if (r === null) {
      console.log(`${TAG} ! 添加策略规则失败`);
      failed = true;
    } else {
      console.log(`${TAG} + 已添加策略规则（${ruleWant}）`);
    }
  }

  // 2) nft 窄放行（插在链顶，确保先于 jump ciscovpn）
  const inputRule = `ip saddr ${TV_IP} ip daddr ${lan.ip} tcp dport ${DEV_PORT} accept`;
  const outputRule = `ip daddr ${TV_IP} tcp dport ${ADB_PORT} accept`;

  let inputChain = root(['nft', 'list', 'chain', 'ip', 'filter', 'INPUT'], { allowFail: true }) || '';
  let outputChain = root(['nft', 'list', 'chain', 'ip', 'filter', 'OUTPUT'], { allowFail: true }) || '';
  if (!inputChain || !outputChain) {
    console.log(`${TAG} ! 未找到 nftables ip filter 链（VPN 未初始化防火墙？）`);
    printManual(lan, subnet);
    return;
  }

  if (nftRuleActive(inputChain, inputRule)) {
    console.log(`${TAG} = INPUT 放行已存在（电视 → 本机 ${DEV_PORT}）`);
  } else {
    const r = root(['nft', 'insert', 'rule', 'ip', 'filter', 'INPUT', 'ip', 'saddr', TV_IP, 'ip', 'daddr', lan.ip, 'tcp', 'dport', String(DEV_PORT), 'accept'], { allowFail: true });
    if (r === null) {
      console.log(`${TAG} ! 添加 INPUT 放行失败`);
      failed = true;
    } else {
      console.log(`${TAG} + 已添加 INPUT 放行（电视 → 本机 ${DEV_PORT}）`);
    }
  }

  if (nftRuleActive(outputChain, outputRule)) {
    console.log(`${TAG} = OUTPUT 放行已存在（本机 → 电视 ${ADB_PORT}）`);
  } else {
    const r = root(['nft', 'insert', 'rule', 'ip', 'filter', 'OUTPUT', 'ip', 'daddr', TV_IP, 'tcp', 'dport', String(ADB_PORT), 'accept'], { allowFail: true });
    if (r === null) {
      console.log(`${TAG} ! 添加 OUTPUT 放行失败`);
      failed = true;
    } else {
      console.log(`${TAG} + 已添加 OUTPUT 放行（本机 → 电视 ${ADB_PORT}）`);
    }
  }

  // 3) 验证是否真的生效
  inputChain = root(['nft', 'list', 'chain', 'ip', 'filter', 'INPUT'], { allowFail: true }) || '';
  outputChain = root(['nft', 'list', 'chain', 'ip', 'filter', 'OUTPUT'], { allowFail: true }) || '';
  const routeGet = run('ip', ['route', 'get', TV_IP], { allowFail: true }) || '';
  const routeOk = routeGet.includes(`dev ${lan.iface}`) && routeGet.includes('table 100');
  const inOk = nftRuleActive(inputChain, inputRule);
  const outOk = nftRuleActive(outputChain, outputRule);

  if (failed || !routeOk || !inOk || !outOk) {
    console.log(`${TAG} ! 规则未完全生效（route=${routeOk ? 'ok' : 'bad'}, input=${inOk ? 'ok' : 'bad'}, output=${outOk ? 'ok' : 'bad'}）`);
    if (!routeOk) console.log(`${TAG}   当前路由：${norm(routeGet.split('\n')[0]) || '无'}`);
    printManual(lan, subnet);
    return;
  }

  console.log(`${TAG} ✓ 规则已生效（电视 ${TV_IP} 走 ${lan.iface}，往返端口已放行）`);
  const reachable = await probeTcp(TV_IP, ADB_PORT);
  if (reachable) {
    console.log(`${TAG} ✓ 电视 ADB ${ADB_PORT} 可达`);
  } else {
    console.log(`${TAG} ! 电视 ${TV_IP}:${ADB_PORT} 暂不可达（电视休眠/无线调试关闭/IP 变了？可用 MUSICSHEET_TV_IP 指定）`);
  }
}

main().catch((e) => {
  console.log(`${TAG} 检查失败（不影响 dev 启动）：${e?.message || e}`);
});
