const bootScreen = document.getElementById("boot-screen");
const coreStatus = document.getElementById("core-status");
const reactorCore = document.getElementById("reactor-core");
const hudWaves = document.getElementById("hud-waves");
const btnActivate = document.getElementById("btn-activate");
const btnTerminate = document.getElementById("btn-terminate");
const txtHeard = document.getElementById("txt-heard");
const txtReply = document.getElementById("txt-reply");

// Tabs
const tabs = {
  core: { btn: document.getElementById("btn-tab-core"), view: document.getElementById("view-core") },
  setup: { btn: document.getElementById("btn-tab-setup"), view: document.getElementById("view-setup") },
  vault: { btn: document.getElementById("btn-tab-vault"), view: document.getElementById("view-vault") }
};

function switchTab(name) {
  Object.keys(tabs).forEach((k) => {
    tabs[k].btn.classList.toggle("active", k === name);
    tabs[k].view.classList.toggle("hidden", k !== name);
  });
  if (name === "setup" && window.JarvisNative) {
    window.JarvisNative.refreshStatus();
  }
}

tabs.core.btn.addEventListener("click", () => switchTab("core"));
tabs.setup.btn.addEventListener("click", () => switchTab("setup"));
tabs.vault.btn.addEventListener("click", () => switchTab("vault"));

function setCoreRunning(running) {
  if (running) {
    coreStatus.textContent = "ONLINE";
    coreStatus.classList.add("online");
    reactorCore.classList.remove("idle");
    hudWaves.classList.remove("paused");
    btnActivate.disabled = true;
    btnTerminate.disabled = false;
  } else {
    coreStatus.textContent = "OFFLINE";
    coreStatus.classList.remove("online");
    reactorCore.classList.add("idle");
    hudWaves.classList.add("paused");
    btnActivate.disabled = false;
    btnTerminate.disabled = true;
  }
}

window.onJarvisUpdate = function (running, heard, reply) {
  setCoreRunning(running);
  if (heard !== null) txtHeard.textContent = heard;
  if (reply !== null) txtReply.textContent = reply;
};

window.onSetupStatus = function (micOk, accOk, batOk, brainOk, running) {
  setCoreRunning(running);

  const stMic = document.getElementById("st-mic");
  stMic.textContent = micOk ? "Granted ✓" : "Tap Grant to allow mic";
  stMic.classList.toggle("done", micOk);

  const stAcc = document.getElementById("st-acc");
  stAcc.textContent = accOk ? "Active ✓" : "Turn ON 'Jarvis Phone & Chat Control'";
  stAcc.classList.toggle("done", accOk);

  const stBat = document.getElementById("st-bat");
  stBat.textContent = batOk ? "Unrestricted ✓" : "Allow background survival";
  stBat.classList.toggle("done", batOk);

  const stBrain = document.getElementById("st-brain");
  if (brainOk) {
    stBrain.textContent = "Loaded & Ready (Offline) ✓";
    stBrain.classList.add("done");
  }
};

window.onBrainProgress = function (pct, msg) {
  const stBrain = document.getElementById("st-brain");
  stBrain.textContent = msg;
  if (pct >= 100) stBrain.classList.add("done");
};

btnActivate.addEventListener("click", () => {
  if (window.JarvisNative) window.JarvisNative.startJarvis();
});

btnTerminate.addEventListener("click", () => {
  if (window.JarvisNative) window.JarvisNative.stopJarvis();
});

document.getElementById("btn-fix-mic").addEventListener("click", () => {
  if (window.JarvisNative) window.JarvisNative.startJarvis();
});

document.getElementById("btn-fix-acc").addEventListener("click", () => {
  if (window.JarvisNative) window.JarvisNative.openAccessibilitySettings();
});

document.getElementById("btn-fix-bat").addEventListener("click", () => {
  if (window.JarvisNative) window.JarvisNative.requestBatteryUnrestricted();
});

document.getElementById("btn-dl-brain").addEventListener("click", () => {
  if (window.JarvisNative) window.JarvisNative.downloadBrain();
});

document.getElementById("btn-save-vault").addEventListener("click", () => {
  const u = document.getElementById("inp-user").value.trim();
  const p = document.getElementById("inp-pass").value.trim();
  if (window.JarvisNative) {
    window.JarvisNative.saveLoginVault(u, p);
    document.getElementById("vault-msg").textContent = "Credentials encrypted & saved.";
  }
});

window.addEventListener("load", () => {
  if (window.JarvisNative) {
    window.JarvisNative.refreshStatus();
    const savedU = window.JarvisNative.getSavedLoginUser();
    if (savedU) document.getElementById("inp-user").value = savedU;
  }
  setTimeout(() => {
    bootScreen.classList.add("hidden");
  }, 1500);
});
