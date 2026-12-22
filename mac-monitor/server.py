#!/usr/bin/env python3
"""
mac-monitor: Apple Silicon macOS + Docker Home Server Telemetry & Admin Dashboard
- Pure Python 3 stdlib (zero external packages)
- Binds strictly to 127.0.0.1:8089 (reverse-proxied by Caddy at https://auth.yhlee.cloud/monitor)
- Zero-Trust Default-Deny: external/Caddy requests require auth-sso admin session (role == "admin")
- Non-blocking background telemetry collectors (2s fast host tick, 6s Docker/disk tick, 15s health tick)
- Whitelisted admin maintenance actions (shell=False, CSRF + admin check)
"""

import collections
import datetime
import json
import os
import re
import signal
import ssl
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOST = os.environ.get("MONITOR_HOST", "127.0.0.1")
PORT = int(os.environ.get("MONITOR_PORT", "8089"))
AUTH_ME_URL = os.environ.get("AUTH_ME_URL", "http://127.0.0.1:8088/api/me")
AUTH_LOGIN_URL = os.environ.get("AUTH_LOGIN_URL", "https://auth.yhlee.cloud/?next=/monitor/")
BASE_DIR = os.path.dirname(os.path.abspath(__file__))
STATIC_DIR = os.path.join(BASE_DIR, "static")

# Ensure launchd inherits Homebrew & Docker CLI paths
EXTRA_PATHS = [
    "/usr/local/bin",
    "/opt/homebrew/bin",
    "/Applications/Docker.app/Contents/Resources/bin",
    "/usr/sbin",
    "/sbin",
    "/usr/bin",
    "/bin",
]
ENV_PATH = ":".join(EXTRA_PATHS + [os.environ.get("PATH", "")])
CMD_ENV = dict(os.environ, PATH=ENV_PATH, LANG="en_US.UTF-8", LC_ALL="en_US.UTF-8")

CONTAINER_NAME_RE = re.compile(r"^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}$")
SSO_TOKEN_RE = re.compile(r"^[0-9a-fA-F]{64}$")

ENDPOINTS_TO_CHECK = [
    ("홈 포털", "https://yhlee.cloud/", "yhlee.cloud"),
    ("웹메일", "https://mail.yhlee.cloud/login", "mail.yhlee.cloud"),
    ("배달 대시보드", "https://delivery.yhlee.cloud/api/health", "delivery.yhlee.cloud"),
    ("통합 SSO", "https://auth.yhlee.cloud/api/health", "auth.yhlee.cloud"),
    ("한글 오목", "https://omok.yhlee.cloud/api/health", "omok.yhlee.cloud"),
    ("테트리스", "https://tetris.yhlee.cloud/api/health", "tetris.yhlee.cloud"),
    ("오락실 런처", "https://arcade.yhlee.cloud/", "arcade.yhlee.cloud"),
]


def run_cmd(args, timeout=8):
    try:
        res = subprocess.run(
            args,
            capture_output=True,
            text=True,
            timeout=timeout,
            env=CMD_ENV,
            shell=False,
        )
        return res.returncode, res.stdout, res.stderr
    except Exception as exc:
        return -1, "", str(exc)


def parse_size_to_bytes(raw):
    if not raw:
        return 0
    s = raw.strip()
    m = re.match(r"^([\d.]+)\s*([a-zA-Z]+)?$", s)
    if not m:
        return 0
    val = float(m.group(1))
    unit = (m.group(2) or "B").upper()
    multipliers = {
        "B": 1,
        "KB": 1000,
        "KIB": 1024,
        "K": 1024,
        "MB": 1000 ** 2,
        "MIB": 1024 ** 2,
        "M": 1024 ** 2,
        "GB": 1000 ** 3,
        "GIB": 1024 ** 3,
        "G": 1024 ** 3,
        "TB": 1000 ** 4,
        "TIB": 1024 ** 4,
    }
    return int(val * multipliers.get(unit, 1))


class TelemetryCollector:
    def __init__(self):
        self.lock = threading.Lock()
        self.stop_event = threading.Event()
        self.refresh_event = threading.Event()

        self.static_info = self._collect_static_info()
        self.fast_data = {}
        self.medium_data = {
            "disks": [],
            "docker": {"available": False, "containers": [], "disk": [], "docker_raw_bytes": 0},
        }
        self.health_data = {"latency": {}, "services": []}
        self.history = collections.deque(maxlen=60)
        self._prev_net = None  # (ts, iface, ibytes, obytes)
        self._last_updated = 0.0

    def _collect_static_info(self):
        _, brand, _ = run_cmd(["sysctl", "-n", "machdep.cpu.brand_string"])
        _, ncpu, _ = run_cmd(["sysctl", "-n", "hw.ncpu"])
        _, p_cores, _ = run_cmd(["sysctl", "-n", "hw.perflevel0.physicalcpu"])
        _, e_cores, _ = run_cmd(["sysctl", "-n", "hw.perflevel1.physicalcpu"])
        _, mem_bytes, _ = run_cmd(["sysctl", "-n", "hw.memsize"])
        _, os_ver, _ = run_cmd(["sw_vers", "-productVersion"])
        _, os_build, _ = run_cmd(["sw_vers", "-buildVersion"])
        _, hostname, _ = run_cmd(["scutil", "--get", "ComputerName"])
        _, boot_raw, _ = run_cmd(["sysctl", "-n", "kern.boottime"])
        boot_sec = 0
        m = re.search(r"sec\s*=\s*(\d+)", boot_raw)
        if m:
            boot_sec = int(m.group(1))
        return {
            "hostname": hostname.strip() or os.uname().nodename,
            "cpu_brand": brand.strip() or "Apple Silicon",
            "cpu_cores": int(ncpu.strip() or 0),
            "p_cores": int(p_cores.strip() or 0) if p_cores.strip().isdigit() else 0,
            "e_cores": int(e_cores.strip() or 0) if e_cores.strip().isdigit() else 0,
            "ram_total_bytes": int(mem_bytes.strip() or 0),
            "os_version": f"macOS {os_ver.strip()} ({os_build.strip()})".strip(),
            "arch": os.uname().machine,
            "boot_epoch": boot_sec,
        }

    def start(self):
        # Populate initial snapshot synchronously so first HTTP call is instant
        self._tick_fast()
        self._tick_medium()
        threading.Thread(target=self._loop_fast, name="fast-metrics", daemon=True).start()
        threading.Thread(target=self._loop_medium, name="medium-metrics", daemon=True).start()
        threading.Thread(target=self._loop_health, name="health-metrics", daemon=True).start()

    def stop(self):
        self.stop_event.set()
        self.refresh_event.set()

    def trigger_refresh(self):
        self.refresh_event.set()

    def _loop_fast(self):
        while not self.stop_event.is_set():
            try:
                self._tick_fast()
            except Exception:
                pass
            self.stop_event.wait(2.0)

    def _loop_medium(self):
        while not self.stop_event.is_set():
            try:
                self._tick_medium()
            except Exception:
                pass
            self.refresh_event.wait(6.0)
            self.refresh_event.clear()

    def _loop_health(self):
        while not self.stop_event.is_set():
            try:
                self._tick_health()
            except Exception:
                pass
            self.stop_event.wait(15.0)

    def _tick_fast(self):
        now = time.time()
        cpu = self._collect_cpu()
        mem = self._collect_memory()
        net = self._collect_network(now)
        procs = self._collect_top_processes()

        uptime_sec = max(0, int(now - self.static_info["boot_epoch"])) if self.static_info["boot_epoch"] else 0
        ts_label = datetime.datetime.now().strftime("%H:%M:%S")
        point = {
            "t": ts_label,
            "cpu": round(cpu["total_pct"], 1),
            "ram": round(mem["used_pct"], 1),
            "rx_kbps": round(net["rx_bps"] / 1024.0, 1),
            "tx_kbps": round(net["tx_bps"] / 1024.0, 1),
        }

        with self.lock:
            self.fast_data = {
                "uptime_sec": uptime_sec,
                "cpu": cpu,
                "memory": mem,
                "network": net,
                "top_processes": procs,
            }
            self.history.append(point)
            self._last_updated = now

    def _collect_cpu(self):
        rc, out, _ = run_cmd(["top", "-l", "2", "-n", "0", "-s", "1"], timeout=6)
        user_pct = 0.0
        sys_pct = 0.0
        idle_pct = 100.0
        load_1, load_5, load_15 = os.getloadavg()
        proc_total = 0
        proc_running = 0
        threads_total = 0
        disk_io_line = ""

        if rc == 0 and out:
            # Take the LAST occurrence (2nd sample = instantaneous CPU delta)
            cpu_matches = re.findall(
                r"CPU usage:\s*([\d.]+)%\s*user,\s*([\d.]+)%\s*sys,\s*([\d.]+)%\s*idle", out
            )
            if cpu_matches:
                u, s, i = cpu_matches[-1]
                user_pct, sys_pct, idle_pct = float(u), float(s), float(i)
            proc_matches = re.findall(
                r"Processes:\s*(\d+)\s*total,\s*(\d+)\s*running.*?(\d+)\s*threads", out
            )
            if proc_matches:
                p_tot, p_run, thr = proc_matches[-1]
                proc_total, proc_running, threads_total = int(p_tot), int(p_run), int(thr)
            disk_matches = re.findall(r"Disks:\s*(.+)", out)
            if disk_matches:
                disk_io_line = disk_matches[-1].strip()

        total_pct = max(0.0, min(100.0, user_pct + sys_pct))
        return {
            "total_pct": round(total_pct, 1),
            "user_pct": round(user_pct, 1),
            "sys_pct": round(sys_pct, 1),
            "idle_pct": round(idle_pct, 1),
            "load_1": round(load_1, 2),
            "load_5": round(load_5, 2),
            "load_15": round(load_15, 2),
            "processes_total": proc_total,
            "processes_running": proc_running,
            "threads_total": threads_total,
            "disk_io_summary": disk_io_line,
        }

    def _collect_memory(self):
        total_bytes = self.static_info["ram_total_bytes"] or (16 * 1024 ** 3)
        rc, out, _ = run_cmd(["vm_stat"], timeout=4)
        page_size = 16384
        pages = {}
        if rc == 0:
            m = re.search(r"page size of (\d+) bytes", out)
            if m:
                page_size = int(m.group(1))
            for line in out.splitlines():
                if ":" in line:
                    k, v = line.split(":", 1)
                    num = v.strip().rstrip(".")
                    if num.isdigit():
                        pages[k.strip()] = int(num)

        active = pages.get("Pages active", 0) * page_size
        inactive = pages.get("Pages inactive", 0) * page_size
        wired = pages.get("Pages wired down", 0) * page_size
        compressed = pages.get("Pages occupied by compressor", 0) * page_size
        speculative = pages.get("Pages speculative", 0) * page_size
        purgeable = pages.get("Pages purgeable", 0) * page_size
        free = pages.get("Pages free", 0) * page_size
        file_backed = pages.get("File-backed pages", 0) * page_size
        app_mem = max(0, pages.get("Anonymous pages", 0) * page_size - purgeable)

        # Activity Monitor formula: App Memory + Wired + Compressed
        used = min(total_bytes, app_mem + wired + compressed)
        if used <= 0:
            used = min(total_bytes, active + wired + compressed)
        cached = file_backed + purgeable
        available = max(0, total_bytes - used)
        used_pct = round((used / total_bytes) * 100.0, 1) if total_bytes else 0.0

        # Swap usage
        swap_total_mb = 0.0
        swap_used_mb = 0.0
        rc_sw, sw_out, _ = run_cmd(["sysctl", "-n", "vm.swapusage"], timeout=3)
        if rc_sw == 0:
            mt = re.search(r"total\s*=\s*([\d.]+)([MG])", sw_out)
            mu = re.search(r"used\s*=\s*([\d.]+)([MG])", sw_out)
            if mt:
                swap_total_mb = float(mt.group(1)) * (1024.0 if mt.group(2) == "G" else 1.0)
            if mu:
                swap_used_mb = float(mu.group(1)) * (1024.0 if mu.group(2) == "G" else 1.0)

        # Memory pressure
        free_pct = 100 - int(used_pct)
        rc_mp, mp_out, _ = run_cmd(["memory_pressure"], timeout=4)
        if rc_mp == 0:
            mp = re.search(r"memory free percentage:\s*(\d+)%", mp_out)
            if mp:
                free_pct = int(mp.group(1))
        pressure_level = "normal" if free_pct >= 35 else ("warn" if free_pct >= 15 else "critical")

        return {
            "total_bytes": total_bytes,
            "used_bytes": used,
            "available_bytes": available,
            "used_pct": used_pct,
            "app_bytes": app_mem,
            "active_bytes": active,
            "wired_bytes": wired,
            "compressed_bytes": compressed,
            "cached_bytes": cached,
            "free_bytes": free + speculative,
            "swap_total_mb": round(swap_total_mb, 1),
            "swap_used_mb": round(swap_used_mb, 1),
            "pressure_free_pct": free_pct,
            "pressure_level": pressure_level,
        }

    def _collect_network(self, now):
        default_if = "en0"
        gateway = ""
        rc_rt, rt_out, _ = run_cmd(["route", "-n", "get", "default"], timeout=3)
        if rc_rt == 0:
            mi = re.search(r"interface:\s*(\S+)", rt_out)
            mg = re.search(r"gateway:\s*(\S+)", rt_out)
            if mi:
                default_if = mi.group(1)
            if mg:
                gateway = mg.group(1)

        rc_ns, ns_out, _ = run_cmd(["netstat", "-ibn"], timeout=4)
        lan_ip = ""
        ibytes = 0
        obytes = 0
        ierrs = 0
        oerrs = 0
        interfaces = {}
        if rc_ns == 0:
            for line in ns_out.splitlines()[1:]:
                cols = line.split()
                if len(cols) < 10:
                    continue
                name = cols[0]
                net_col = cols[2]
                addr_col = cols[3]
                if net_col.startswith("<Link#"):
                    # Link row may omit MAC address column (e.g. lo0/utun0)
                    # Find numeric tail: Ipkts Ierrs Ibytes Opkts Oerrs Obytes Coll
                    if len(cols) >= 11 and cols[-7].isdigit() and cols[-5].isdigit() and cols[-2].isdigit():
                        ib = int(cols[-5])
                        ob = int(cols[-2])
                        ie = int(cols[-6]) if cols[-6].isdigit() else 0
                        oe = int(cols[-3]) if cols[-3].isdigit() else 0
                    elif len(cols) >= 10 and cols[-5].isdigit() and cols[-2].isdigit():
                        ib = int(cols[-5])
                        ob = int(cols[-2])
                        ie = int(cols[-6]) if cols[-6].isdigit() else 0
                        oe = int(cols[-3]) if cols[-3].isdigit() else 0
                    else:
                        continue
                    interfaces[name] = {
                        "name": name,
                        "ip": "",
                        "ibytes": ib,
                        "obytes": ob,
                        "ierrs": ie,
                        "oerrs": oe,
                    }
                    if name == default_if:
                        ibytes, obytes, ierrs, oerrs = ib, ob, ie, oe
                elif re.match(r"^\d+\.\d+\.\d+\.\d+$", addr_col):
                    if name in interfaces and not interfaces[name]["ip"]:
                        interfaces[name]["ip"] = addr_col
                    if name == default_if and not lan_ip:
                        lan_ip = addr_col

        rx_bps = 0.0
        tx_bps = 0.0
        if self._prev_net and self._prev_net[1] == default_if:
            dt = now - self._prev_net[0]
            if dt > 0.2:
                rx_bps = max(0.0, (ibytes - self._prev_net[2]) / dt)
                tx_bps = max(0.0, (obytes - self._prev_net[3]) / dt)
        self._prev_net = (now, default_if, ibytes, obytes)

        # TCP states
        tcp_states = {"ESTABLISHED": 0, "LISTEN": 0, "TIME_WAIT": 0, "CLOSE_WAIT": 0}
        rc_tcp, tcp_out, _ = run_cmd(["netstat", "-an", "-p", "tcp"], timeout=4)
        if rc_tcp == 0:
            for line in tcp_out.splitlines():
                if not line.startswith("tcp"):
                    continue
                parts = line.split()
                if len(parts) >= 6 and parts[5] in tcp_states:
                    tcp_states[parts[5]] += 1

        active_ifaces = [
            v for k, v in interfaces.items()
            if (v["ibytes"] > 0 or v["obytes"] > 0 or v["ip"]) and not k.startswith("lo")
        ]
        active_ifaces.sort(key=lambda x: (x["name"] != default_if, -(x["ibytes"] + x["obytes"])))

        return {
            "interface": default_if,
            "lan_ip": lan_ip,
            "gateway": gateway,
            "rx_bps": round(rx_bps, 1),
            "tx_bps": round(tx_bps, 1),
            "total_rx_bytes": ibytes,
            "total_tx_bytes": obytes,
            "ierrs": ierrs,
            "oerrs": oerrs,
            "tcp_states": tcp_states,
            "interfaces": active_ifaces[:6],
        }

    def _collect_top_processes(self):
        rc, out, _ = run_cmd(["ps", "-Ao", "pid,pcpu,pmem,rss,comm", "-r"], timeout=4)
        procs = []
        if rc == 0:
            for line in out.splitlines()[1:10]:
                parts = line.strip().split(None, 4)
                if len(parts) < 5:
                    continue
                try:
                    pid = int(parts[0])
                    cpu = float(parts[1])
                    mem = float(parts[2])
                    rss_mb = round(int(parts[3]) / 1024.0, 1)
                    name = os.path.basename(parts[4].strip())[:32]
                    procs.append({
                        "pid": pid,
                        "cpu_pct": round(cpu, 1),
                        "mem_pct": round(mem, 1),
                        "rss_mb": rss_mb,
                        "name": name,
                    })
                except ValueError:
                    continue
        return procs[:8]

    def _tick_medium(self):
        disks = self._collect_disks()
        docker_info = self._collect_docker()
        with self.lock:
            self.medium_data = {
                "disks": disks,
                "docker": docker_info,
            }

    def _collect_disks(self):
        targets = []
        if os.path.exists("/System/Volumes/Data"):
            targets.append(("내장 SSD (macOS)", "/System/Volumes/Data"))
        else:
            targets.append(("내장 SSD (/)", "/"))

        if os.path.isdir("/Volumes"):
            for entry in sorted(os.listdir("/Volumes")):
                full = os.path.join("/Volumes", entry)
                if os.path.islink(full) or not os.path.ismount(full):
                    continue
                if entry in ("Macintosh HD", "Preboot", "Recovery", "VM"):
                    continue
                targets.append((f"외장 볼륨 ({entry})", full))

        results = []
        seen_devs = set()
        for label, mount_path in targets:
            rc, out, _ = run_cmd(["df", "-k", mount_path], timeout=4)
            if rc != 0:
                continue
            lines = out.strip().splitlines()
            if len(lines) < 2:
                continue
            parts = lines[1].split()
            if len(parts) < 5:
                continue
            dev = parts[0]
            if dev in seen_devs:
                continue
            seen_devs.add(dev)
            total_b = int(parts[1]) * 1024
            avail_b = int(parts[3]) * 1024
            # APFS container used = total - avail (reflects actual free headroom on shared APFS container)
            used_b = max(0, total_b - avail_b)
            cap_pct = round((used_b / total_b) * 100.0, 1) if total_b else 0.0
            avail_gb = avail_b / (1024 ** 3)
            level = "critical" if (mount_path == "/System/Volumes/Data" and avail_gb < 10.0) else (
                "warn" if (mount_path == "/System/Volumes/Data" and avail_gb < 20.0) or cap_pct >= 90.0 else "normal"
            )
            results.append({
                "label": label,
                "mount": mount_path,
                "device": dev,
                "total_bytes": total_b,
                "used_bytes": used_b,
                "avail_bytes": avail_b,
                "used_pct": cap_pct,
                "level": level,
            })
        return results

    def _collect_docker(self):
        rc_ps, ps_out, _ = run_cmd(["docker", "ps", "-a", "--format", "{{json .}}"], timeout=6)
        if rc_ps != 0:
            return {"available": False, "containers": [], "disk": [], "docker_raw_bytes": 0}

        containers_map = {}
        order = []
        for line in ps_out.splitlines():
            line = line.strip()
            if not line:
                continue
            try:
                c = json.loads(line)
            except Exception:
                continue
            name = c.get("Names", "")
            order.append(name)
            state = (c.get("State") or "").lower()
            containers_map[name] = {
                "id": (c.get("ID") or "")[:12],
                "name": name,
                "image": c.get("Image", ""),
                "state": state,
                "running": state == "running",
                "status": c.get("Status", ""),
                "ports": c.get("Ports", ""),
                "cpu_pct": 0.0,
                "mem_usage": "0B / 0B",
                "mem_used_bytes": 0,
                "mem_limit_bytes": 0,
                "mem_pct": 0.0,
                "net_io": "0B / 0B",
                "block_io": "0B / 0B",
                "pids": 0,
            }

        rc_st, st_out, _ = run_cmd(["docker", "stats", "--no-stream", "--format", "{{json .}}"], timeout=10)
        total_cpu = 0.0
        total_mem_bytes = 0
        if rc_st == 0:
            for line in st_out.splitlines():
                line = line.strip()
                if not line:
                    continue
                try:
                    s = json.loads(line)
                except Exception:
                    continue
                name = s.get("Name", "")
                if name not in containers_map:
                    continue
                cpu_val = float((s.get("CPUPerc") or "0").replace("%", "").strip() or 0)
                mem_pct = float((s.get("MemPerc") or "0").replace("%", "").strip() or 0)
                mem_usage_raw = s.get("MemUsage", "0B / 0B")
                m_parts = mem_usage_raw.split("/")
                mem_used_b = parse_size_to_bytes(m_parts[0]) if len(m_parts) >= 1 else 0
                mem_lim_b = parse_size_to_bytes(m_parts[1]) if len(m_parts) >= 2 else 0
                pids_raw = (s.get("PIDs") or "0").strip()
                pids = int(pids_raw) if pids_raw.isdigit() else 0

                containers_map[name].update({
                    "cpu_pct": round(cpu_val, 2),
                    "mem_usage": mem_usage_raw,
                    "mem_used_bytes": mem_used_b,
                    "mem_limit_bytes": mem_lim_b,
                    "mem_pct": round(mem_pct, 2),
                    "net_io": s.get("NetIO", "0B / 0B"),
                    "block_io": s.get("BlockIO", "0B / 0B"),
                    "pids": pids,
                })
                total_cpu += cpu_val
                total_mem_bytes += mem_used_b

        containers = [containers_map[n] for n in order]
        containers.sort(key=lambda x: (not x["running"], -x["mem_used_bytes"], x["name"]))

        disk_items = []
        rc_df, df_out, _ = run_cmd(["docker", "system", "df", "--format", "{{json .}}"], timeout=8)
        if rc_df == 0:
            for line in df_out.splitlines():
                line = line.strip()
                if not line:
                    continue
                try:
                    d = json.loads(line)
                    disk_items.append({
                        "type": d.get("Type", ""),
                        "total_count": d.get("TotalCount", "0"),
                        "active": d.get("Active", "0"),
                        "size": d.get("Size", "0B"),
                        "size_bytes": parse_size_to_bytes(d.get("Size", "0B")),
                        "reclaimable": d.get("Reclaimable", "0B"),
                    })
                except Exception:
                    continue

        docker_raw_bytes = 0
        raw_path = os.path.expanduser(
            "~/Library/Containers/com.docker.docker/Data/vms/0/data/Docker.raw"
        )
        if os.path.exists(raw_path):
            try:
                st = os.stat(raw_path)
                docker_raw_bytes = st.st_blocks * 512
            except Exception:
                pass

        running_cnt = sum(1 for c in containers if c["running"])
        return {
            "available": True,
            "running_count": running_cnt,
            "total_count": len(containers),
            "total_cpu_pct": round(total_cpu, 2),
            "total_mem_bytes": total_mem_bytes,
            "docker_raw_bytes": docker_raw_bytes,
            "disk": disk_items,
            "containers": containers,
        }

    def _tick_health(self):
        gateway = ""
        with self.lock:
            gateway = self.fast_data.get("network", {}).get("gateway", "")

        latency = {
            "gateway_ms": self._ping_ms(gateway) if gateway else None,
            "cloudflare_ms": self._ping_ms("1.1.1.1"),
            "google_ms": self._ping_ms("8.8.8.8"),
        }

        ctx = ssl.create_default_context()
        services = []
        for label, url, host in ENDPOINTS_TO_CHECK:
            t0 = time.monotonic()
            code = 0
            ok = False
            try:
                req = urllib.request.Request(url, headers={"User-Agent": "yhlee-mac-monitor/1.0"})
                with urllib.request.urlopen(req, timeout=4, context=ctx) as resp:
                    code = resp.status
                    ok = 200 <= code < 400
            except urllib.error.HTTPError as he:
                code = he.code
                ok = 200 <= code < 400
            except Exception:
                code = 0
                ok = False
            ms = round((time.monotonic() - t0) * 1000.0, 1)
            services.append({"label": label, "host": host, "status": code, "ok": ok, "ms": ms})

        with self.lock:
            self.health_data = {"latency": latency, "services": services}

    def _ping_ms(self, target):
        if not target:
            return None
        rc, out, _ = run_cmd(["ping", "-c", "1", "-W", "1500", target], timeout=3)
        if rc != 0:
            return None
        m = re.search(r"time=([\d.]+)\s*ms", out)
        return round(float(m.group(1)), 1) if m else None

    def snapshot(self):
        with self.lock:
            return {
                "timestamp": datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
                "host": self.static_info,
                "fast": self.fast_data,
                "disks": self.medium_data.get("disks", []),
                "docker": self.medium_data.get("docker", {}),
                "health": self.health_data,
                "history": list(self.history),
            }


COLLECTOR = TelemetryCollector()


def verify_sso_admin(cookie_header):
    """Strictly verify __Host-yhlee_sso session cookie against local auth-sso:8088/api/me."""
    if not cookie_header:
        return None
    token = None
    for part in cookie_header.split(";"):
        if "=" in part:
            k, v = part.split("=", 1)
            k = k.strip()
            v = v.strip()
            if k == "__Host-yhlee_sso" and SSO_TOKEN_RE.match(v):
                token = v
                break
    if not token:
        return None

    try:
        req = urllib.request.Request(
            AUTH_ME_URL,
            headers={
                "Cookie": f"__Host-yhlee_sso={token}",
                "X-Forwarded-Proto": "https",
            },
        )
        with urllib.request.urlopen(req, timeout=3) as resp:
            if resp.status != 200:
                return None
            data = json.loads(resp.read().decode("utf-8"))
            if data.get("authenticated") and isinstance(data.get("user"), dict):
                return data["user"]
    except Exception:
        return None
    return None


def get_valid_container_names():
    rc, out, _ = run_cmd(["docker", "ps", "-a", "--format", "{{.Names}}"], timeout=5)
    if rc != 0:
        return set()
    return {line.strip() for line in out.splitlines() if line.strip()}


class MonitorHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        # Quiet normal access logs; keep stderr clean
        pass

    def _authenticate(self, is_api=False):
        # Zero-Trust: EVERY request (including direct localhost/host.docker.internal)
        # must present a valid __Host-yhlee_sso admin session cookie.
        user = verify_sso_admin(self.headers.get("Cookie", ""))
        if not user:
            if is_api:
                self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "관리자 로그인이 필요합니다."})
            else:
                self.send_response(HTTPStatus.FOUND)
                self.send_header("Location", AUTH_LOGIN_URL)
                self.send_header("Cache-Control", "no-store")
                self.send_header("Content-Length", "0")
                self.end_headers()
            return None

        if user.get("role") != "admin":
            if is_api:
                self._send_json(HTTPStatus.FORBIDDEN, {"error": "관리자 계정만 접근할 수 있습니다."})
            else:
                body = "<h1>403 Forbidden</h1><p>관리자 계정만 서버 모니터에 접근할 수 있습니다.</p>".encode("utf-8")
                self.send_response(HTTPStatus.FORBIDDEN)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Cache-Control", "no-store")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            return None

        return {
            "username": user.get("username", "admin"),
            "role": "admin",
            "mode": "sso",
        }

    def _verify_csrf(self):
        xrw = (self.headers.get("X-Requested-With") or "").strip().lower()
        if xrw != "fetch":
            return False, "필수 보안 헤더(X-Requested-With)가 누락되었습니다."
        sfs = (self.headers.get("Sec-Fetch-Site") or "").strip().lower()
        if sfs and sfs not in ("same-origin", "none"):
            return False, "허용되지 않은 교차 출처 요청입니다."
        origin = (self.headers.get("Origin") or "").strip()
        if origin:
            parsed = urllib.parse.urlparse(origin)
            origin_host = parsed.netloc.lower()
            if origin_host != "auth.yhlee.cloud":
                return False, "Origin 헤더가 일치하지 않습니다."
        return True, ""

    def _send_bytes(self, status, content_type, data, cache_control="no-store"):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Cache-Control", cache_control)
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _send_json(self, status, obj):
        payload = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self._send_bytes(status, "application/json; charset=utf-8", payload)

    def _serve_static(self, filename, content_type):
        full = os.path.join(STATIC_DIR, filename)
        if not os.path.isfile(full):
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})
            return
        with open(full, "rb") as f:
            data = f.read()
        self._send_bytes(HTTPStatus.OK, content_type, data, cache_control="no-store, must-revalidate")

    def _read_json_body(self, max_bytes=4096):
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            return None
        if length < 0 or length > max_bytes:
            return None
        raw = self.rfile.read(length) if length > 0 else b"{}"
        try:
            return json.loads(raw.decode("utf-8"))
        except Exception:
            return None

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path

        if path == "/api/health":
            self._send_json(HTTPStatus.OK, {"status": "ok"})
            return

        is_api = path.startswith("/api/")
        user = self._authenticate(is_api=is_api)
        if not user:
            return

        if path in ("/", "/index.html"):
            self._serve_static("index.html", "text/html; charset=utf-8")
        elif path == "/styles.css":
            self._serve_static("styles.css", "text/css; charset=utf-8")
        elif path == "/app.js":
            self._serve_static("app.js", "application/javascript; charset=utf-8")
        elif path == "/api/metrics":
            snap = COLLECTOR.snapshot()
            snap["viewer"] = user
            self._send_json(HTTPStatus.OK, snap)
        elif path == "/api/docker/logs":
            qs = urllib.parse.parse_qs(parsed.query)
            container = (qs.get("container") or [""])[0].strip()
            tail_raw = (qs.get("tail") or ["120"])[0].strip()
            tail = max(20, min(300, int(tail_raw))) if tail_raw.isdigit() else 120
            if not CONTAINER_NAME_RE.match(container) or container not in get_valid_container_names():
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": "유효하지 않은 컨테이너 이름입니다."})
                return
            rc, out, err = run_cmd(
                ["docker", "logs", "--tail", str(tail), "--timestamps", container],
                timeout=8,
            )
            combined = (out or "") + (("\n" + err) if err else "")
            self._send_json(
                HTTPStatus.OK,
                {
                    "container": container,
                    "tail": tail,
                    "ok": rc == 0,
                    "logs": combined[-40000:] if combined else "(로그 없음)",
                },
            )
        else:
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})

    def do_POST(self):
        parsed = urllib.parse.urlparse(self.path)
        path = parsed.path

        user = self._authenticate(is_api=True)
        if not user:
            return

        csrf_ok, csrf_msg = self._verify_csrf()
        if not csrf_ok:
            self._send_json(HTTPStatus.FORBIDDEN, {"error": csrf_msg})
            return

        if path == "/api/refresh":
            COLLECTOR.trigger_refresh()
            self._send_json(HTTPStatus.OK, {"ok": True, "message": "즉시 갱신 요청 완료"})
            return

        if path == "/api/docker/prune-builder":
            rc, out, err = run_cmd(["docker", "builder", "prune", "-af"], timeout=45)
            COLLECTOR.trigger_refresh()
            summary = ""
            for line in (out or "").splitlines():
                if "reclaimed" in line.lower():
                    summary = line.strip()
            self._send_json(
                HTTPStatus.OK if rc == 0 else HTTPStatus.INTERNAL_SERVER_ERROR,
                {
                    "ok": rc == 0,
                    "message": summary or ("빌드 캐시 정리 완료" if rc == 0 else err.strip()),
                    "output": (out or err)[-4000:],
                },
            )
            return

        if path == "/api/docker/prune-images":
            rc, out, err = run_cmd(["docker", "image", "prune", "-f"], timeout=45)
            COLLECTOR.trigger_refresh()
            summary = ""
            for line in (out or "").splitlines():
                if "reclaimed" in line.lower():
                    summary = line.strip()
            self._send_json(
                HTTPStatus.OK if rc == 0 else HTTPStatus.INTERNAL_SERVER_ERROR,
                {
                    "ok": rc == 0,
                    "message": summary or ("미사용 이미지 정리 완료" if rc == 0 else err.strip()),
                    "output": (out or err)[-4000:],
                },
            )
            return

        if path == "/api/docker/restart":
            body = self._read_json_body()
            if not isinstance(body, dict):
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": "잘못된 요청 형식입니다."})
                return
            container = str(body.get("container") or "").strip()
            if not CONTAINER_NAME_RE.match(container) or container not in get_valid_container_names():
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": "존재하지 않는 컨테이너입니다."})
                return
            rc, out, err = run_cmd(["docker", "restart", container], timeout=30)
            COLLECTOR.trigger_refresh()
            self._send_json(
                HTTPStatus.OK if rc == 0 else HTTPStatus.INTERNAL_SERVER_ERROR,
                {
                    "ok": rc == 0,
                    "container": container,
                    "message": f"{container} 컨테이너를 재시작했습니다." if rc == 0 else (err.strip() or "재시작 실패"),
                },
            )
            return

        self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})


def main():
    COLLECTOR.start()
    server = ThreadingHTTPServer((HOST, PORT), MonitorHandler)
    server.daemon_threads = True

    def handle_sig(_signum, _frame):
        COLLECTOR.stop()
        threading.Thread(target=server.shutdown, daemon=True).start()

    signal.signal(signal.SIGTERM, handle_sig)
    signal.signal(signal.SIGINT, handle_sig)

    print(f"mac-monitor listening on http://{HOST}:{PORT}", flush=True)
    try:
        server.serve_forever(poll_interval=0.5)
    finally:
        COLLECTOR.stop()
        server.server_close()


if __name__ == "__main__":
    main()
