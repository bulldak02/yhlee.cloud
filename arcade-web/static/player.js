(() => {
  "use strict";

  const ALLOWED_CORES = new Set([
    "fbneo",
    "mame2003_plus",
    "dos",
    "snes",
    "nes",
    "gba",
    "segaMD",
  ]);

  let launched = false;
  let currentCore = "";
  let currentSpeed = 1;

  function applyFastForward(ratio) {
    const allowed = ratio === 3 || ratio === 6 ? ratio : 1;
    currentSpeed = allowed;
    const emu = window.EJS_emulator;
    if (emu && emu.started && emu.gameManager) {
      try {
        if (allowed > 1) {
          const strRatio = `${allowed}.0`;
          if (typeof emu.changeSettingOption === "function") {
            emu.changeSettingOption("ff-ratio", strRatio);
            emu.changeSettingOption("fastForward", "enabled");
          } else {
            emu.gameManager.setFastForwardRatio(allowed);
            emu.gameManager.toggleFastForward(1);
          }
        } else {
          if (typeof emu.changeSettingOption === "function") {
            emu.changeSettingOption("fastForward", "disabled");
          } else {
            emu.gameManager.toggleFastForward(0);
          }
        }
      } catch (_) {}
    }
    if (window.parent && window.parent !== window) {
      window.parent.postMessage(
        { type: "ARCADE_SPEED_STATE", ratio: currentSpeed },
        window.location.origin
      );
    }
  }

  function cycleFastForward() {
    const next = currentSpeed === 1 ? 3 : currentSpeed === 3 ? 6 : 1;
    applyFastForward(next);
  }

  async function resolveNamedRomUrl(romUrl) {
    if (!/^\/api\/roms\/\d+$/.test(romUrl)) return romUrl;
    try {
      const res = await fetch(romUrl, { method: "HEAD" });
      const fname = res.headers.get("x-rom-filename");
      if (fname && /^[A-Za-z0-9._-]+$/.test(fname)) {
        return `${romUrl}/${encodeURIComponent(fname)}`;
      }
    } catch (_) {}
    return romUrl;
  }

  function migrateOldDefaultControls() {
    try {
      if (localStorage.getItem("arcade_keymap_v2") === "1") return;
      for (let i = 0; i < localStorage.length; i++) {
        const k = localStorage.key(i);
        if (!k || !k.startsWith("ejs-") || !k.endsWith("-settings")) continue;
        const raw = localStorage.getItem(k);
        if (!raw) continue;
        const parsed = JSON.parse(raw);
        if (
          parsed &&
          parsed.controlSettings &&
          parsed.controlSettings[0] &&
          parsed.controlSettings[0][2] &&
          parsed.controlSettings[0][2].value === 86
        ) {
          parsed.controlSettings[0][2].value = 16; // v(86) -> Shift(16)
          if (parsed.controlSettings[0][24] && parsed.controlSettings[0][24].value === 49) {
            parsed.controlSettings[0][24].value = 113; // 1 -> F2
          }
          localStorage.setItem(k, JSON.stringify(parsed));
        }
      }
      localStorage.setItem("arcade_keymap_v2", "1");
    } catch (_) {}
  }

  function migrateDosEscFriendlySettings() {
    try {
      if (localStorage.getItem("arcade_dos_esc_v1") === "1") return;
      for (let i = 0; i < localStorage.length; i++) {
        const k = localStorage.key(i);
        if (!k || !k.includes("dosbox_pure") || !k.endsWith("-settings")) continue;
        const raw = localStorage.getItem(k);
        if (!raw) continue;
        const parsed = JSON.parse(raw);
        if (parsed && parsed.settings) {
          parsed.settings.lockMouse = "disabled";
          parsed.settings.dosbox_pure_mouse_input = "direct";
          localStorage.setItem(k, JSON.stringify(parsed));
        }
      }
      localStorage.setItem("arcade_dos_esc_v1", "1");
    } catch (_) {}
  }

  function focusGameRoot() {
    try {
      window.focus();
      const target =
        currentCore === "dos"
          ? document.querySelector("#emu-root canvas") || document.getElementById("emu-root")
          : document.getElementById("emu-root");
      if (target) {
        if (!target.hasAttribute("tabindex")) target.setAttribute("tabindex", "-1");
        target.focus({ preventScroll: true });
      }
    } catch (_) {}
  }

  function installKeyboardHelpers(core) {
    // Global F8 fast-forward toggle (1x -> 3x -> 6x -> 1x) & F9 / Alt+Enter fullscreen toggle (keeps ESC free for in-game menu!)
    window.addEventListener(
      "keydown",
      (ev) => {
        if (ev.code === "F8" && !ev.repeat) {
          ev.preventDefault();
          ev.stopPropagation();
          cycleFastForward();
          return;
        }
        if ((ev.code === "F9" || (ev.altKey && ev.code === "Enter")) && !ev.repeat) {
          ev.preventDefault();
          ev.stopPropagation();
          if (window.parent && window.parent !== window) {
            window.parent.postMessage(
              { type: "ARCADE_TOGGLE_FULLSCREEN" },
              window.location.origin
            );
          }
        }
      },
      true
    );

    // PC DOS uses full keyboard + canvas pointer lock directly — never hijack keys or steal canvas focus on pointerdown!
    if (core === "dos") return;

    document.addEventListener("pointerdown", () => {
      setTimeout(focusGameRoot, 0);
    });

    const handleExtraKey = (ev, isDown) => {
      const emu = window.EJS_emulator;
      if (!emu || !emu.started || !emu.gameManager) return;
      if (emu.isPopupOpen && emu.isPopupOpen()) return;
      if (emu.settingsMenu && emu.settingsMenu.style.display !== "none") return;

      // Always keep focus on #emu-root so EmulatorJS captures arrows / Z / X / A / S / Shift / Enter
      const root = document.getElementById("emu-root");
      if (root && document.activeElement !== root) {
        focusGameRoot();
      }

      // Extra intuitive MAME shortcuts in addition to Shift (Coin) and Enter (Start):
      // Digit5 or KeyV -> INSERT COIN / SELECT (button 2)
      // Digit1         -> 1P START (button 3)
      let btn = -1;
      if (ev.code === "Digit5" || ev.code === "KeyV") btn = 2;
      else if (ev.code === "Digit1") btn = 3;

      if (btn !== -1) {
        if (ev.repeat) return;
        ev.preventDefault();
        try {
          emu.gameManager.simulateInput(0, btn, isDown ? 1 : 0);
        } catch (_) {}
      }
    };

    window.addEventListener("keydown", (ev) => handleExtraKey(ev, true), true);
    window.addEventListener("keyup", (ev) => handleExtraKey(ev, false), true);
  }

  async function bootEmulator({ romUrl, core, gameName, biosUrl, biosUrls }) {
    if (launched) return;
    if (!romUrl || !ALLOWED_CORES.has(core)) {
      const msg = document.getElementById("player-loading-text");
      if (msg) msg.textContent = "유효하지 않은 게임 또는 코어 설정입니다.";
      return;
    }
    launched = true;
    currentCore = core;
    currentSpeed = 1;

    migrateOldDefaultControls();
    if (core === "dos") migrateDosEscFriendlySettings();
    installKeyboardHelpers(core);

    const finalRomUrl = await resolveNamedRomUrl(romUrl);

    const loading = document.getElementById("player-loading");
    if (loading) loading.classList.add("hidden");

    window.EJS_player = "#emu-root";
    window.EJS_core = core;
    window.EJS_gameUrl = finalRomUrl;
    window.EJS_gameName = String(gameName || "Arcade").slice(0, 80);
    window.EJS_pathtodata = `${window.location.origin}/emulatorjs/`;
    window.EJS_language = "ko";
    window.EJS_startOnLoaded = true;
    window.EJS_color = "#8b5cf6";
    window.EJS_AdUrl = "";
    // DOSBox-Pure requires SharedArrayBuffer/pthreads (enabled via COOP+COEP headers); keep false for other cores
    window.EJS_threads = core === "dos";
    if (core === "dos") {
      // Disable Pointer Lock & EmulatorJS right-click popup so ESC always opens in-game menus (e.g. Legend of Heroes IV)
      window.EJS_defaultOptions = {
        dosbox_pure_mouse_input: "direct",
        lockMouse: "disabled",
      };
      window.EJS_Buttons = {
        rightClick: false,
      };
    }
    window.EJS_defaultControls = {
      0: {
        0: { value: "x", value2: "BUTTON_2" },
        1: { value: "s", value2: "BUTTON_4" },
        2: { value: "shift", value2: "SELECT" },
        3: { value: "enter", value2: "START" },
        4: { value: "up arrow", value2: "DPAD_UP" },
        5: { value: "down arrow", value2: "DPAD_DOWN" },
        6: { value: "left arrow", value2: "DPAD_LEFT" },
        7: { value: "right arrow", value2: "DPAD_RIGHT" },
        8: { value: "z", value2: "BUTTON_1" },
        9: { value: "a", value2: "BUTTON_3" },
        10: { value: "q", value2: "LEFT_TOP_SHOULDER" },
        11: { value: "e", value2: "RIGHT_TOP_SHOULDER" },
        12: { value: "tab", value2: "LEFT_BOTTOM_SHOULDER" },
        13: { value: "r", value2: "RIGHT_BOTTOM_SHOULDER" },
        14: { value: "", value2: "LEFT_STICK" },
        15: { value: "", value2: "RIGHT_STICK" },
        16: { value: "h", value2: "LEFT_STICK_X:+1" },
        17: { value: "f", value2: "LEFT_STICK_X:-1" },
        18: { value: "g", value2: "LEFT_STICK_Y:+1" },
        19: { value: "t", value2: "LEFT_STICK_Y:-1" },
        20: { value: "l", value2: "RIGHT_STICK_X:+1" },
        21: { value: "j", value2: "RIGHT_STICK_X:-1" },
        22: { value: "k", value2: "RIGHT_STICK_Y:+1" },
        23: { value: "i", value2: "RIGHT_STICK_Y:-1" },
        24: { value: "f2" },
        25: { value: "f4" },
        26: { value: "f3" },
        27: {},
        28: {},
        29: {},
      },
      1: {},
      2: {},
      3: {},
    };
    const rawBiosList = Array.isArray(biosUrls) && biosUrls.length > 0
      ? biosUrls
      : biosUrl
      ? [biosUrl]
      : [];
    const safeBiosList = Array.from(
      new Set(
        rawBiosList
          .map((u) => String(u || "").trim())
          .filter((u) => u.startsWith("/api/bios/"))
      )
    );

    const pendingArcadeFiles = [];
    const isArcadeCore = core === "fbneo" || core === "mame2003_plus";
    if (safeBiosList.length > 0) {
      if (isArcadeCore) {
        const fetched = await Promise.all(
          safeBiosList.map(async (url) => {
            try {
              const res = await fetch(url);
              if (!res.ok) return null;
              const buf = await res.arrayBuffer();
              const fname = (url.split("/").pop() || "").replace(/[^A-Za-z0-9._-]/g, "");
              if (!fname) return null;
              return { name: fname, bytes: new Uint8Array(buf) };
            } catch (_) {
              return null;
            }
          })
        );
        for (const item of fetched) {
          if (item) pendingArcadeFiles.push(item);
        }
      } else {
        try {
          const biosRes = await fetch(safeBiosList[0], { method: "HEAD" });
          if (biosRes.ok) window.EJS_biosUrl = safeBiosList[0];
        } catch (_) {}
      }
    }

    // Write intact arcade BIOS / device / parent zips (e.g. /neogeo.zip, /namco51.zip, /vulcan.zip)
    // into Emscripten FS root as Uint8Array before RetroArch callMain runs
    // (avoids EmulatorJS v4.2.3 unzip/ArrayBuffer bugs and supports multi-device ROMs).
    if (pendingArcadeFiles.length > 0) {
      let wrappedRuntime;
      Object.defineProperty(window, "EJS_Runtime", {
        configurable: true,
        set(fn) {
          wrappedRuntime = function (cfg) {
            return fn(cfg).then((mod) => {
              for (const item of pendingArcadeFiles) {
                try {
                  mod.FS.writeFile("/" + item.name, item.bytes);
                } catch (_) {}
              }
              return mod;
            });
          };
        },
        get() {
          return wrappedRuntime;
        },
      });
    }
    window.EJS_onGameStart = () => {
      focusGameRoot();
      setTimeout(focusGameRoot, 250);
      if (window.parent && window.parent !== window) {
        window.parent.postMessage({ type: "ARCADE_GAME_STARTED" }, window.location.origin);
      }
    };

    const script = document.createElement("script");
    script.src = "/emulatorjs/loader.js";
    script.async = false;
    document.body.appendChild(script);
  }

  // Support same-origin postMessage from parent launcher (for server ROMs or local Blob ROMs)
  window.addEventListener("message", (ev) => {
    if (ev.origin !== window.location.origin) return;
    const data = ev.data;
    if (!data) return;
    if (data.type === "ARCADE_SET_SPEED") {
      applyFastForward(Number(data.ratio) || 1);
      focusGameRoot();
      return;
    }
    if (data.type !== "ARCADE_LAUNCH") return;
    const romUrl = String(data.romUrl || "");
    const isSafeUrl =
      romUrl.startsWith("/api/roms/") || romUrl.startsWith("blob:");
    if (!isSafeUrl) return;
    bootEmulator({
      romUrl,
      core: String(data.core || "fbneo"),
      gameName: String(data.gameName || "Arcade"),
      biosUrl: data.biosUrl ? String(data.biosUrl) : "",
      biosUrls: Array.isArray(data.biosUrls) ? data.biosUrls.map((u) => String(u || "")) : [],
    });
  });

  // Notify parent that player iframe is ready
  if (window.parent && window.parent !== window) {
    window.parent.postMessage({ type: "ARCADE_PLAYER_READY" }, window.location.origin);
  }
})();
