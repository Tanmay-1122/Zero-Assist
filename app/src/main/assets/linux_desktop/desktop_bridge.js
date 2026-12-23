'use strict';

/*
 * Zero-Assist XFCE Linux desktop helper.
 *
 * Runs inside the desktop-only PRoot invocation (the persistent desktop
 * workspace is mounted at /desktop, and the helper directory at
 * /opt/zeroclaw-desktop). It starts Xvfb on :2, a private D-Bus session
 * daemon, and an XFCE session, then accepts newline-delimited JSON commands
 * on stdin and replies with newline-delimited JSON on stdout.
 *
 * Input is driven with xdotool and screenshots are captured with scrot. No
 * shell bridge, TCP port, or other host entry point is exposed.
 */

const { spawn } = require('child_process');
const fs = require('fs');
const path = require('path');
const readline = require('readline');

const DISPLAY = process.env.ZC_DESKTOP_DISPLAY || ':2';
const DISPLAY_NUM = DISPLAY.replace(/^:/, '').split('.')[0] || '2';
const WIDTH = 1440;
const HEIGHT = 900;
const WORKSPACE = process.env.ZC_DESKTOP_WORKSPACE || '/desktop';
const MAX_TEXT = 8000;
const SCREENSHOT_PATH = '/tmp/zc-desktop-screenshot.jpg';

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

let xvfb = null;
let dbus = null;
let xfce = null;
let shuttingDown = false;
let ready = false;
let screenshotCounter = 0;
let shutdownPromise = null;

function makeError(message, code) {
  const error = new Error(message);
  error.code = code || 'linux_desktop_error';
  return error;
}

function log(...args) {
  process.stderr.write('[desktop-xfce] ' + args.join(' ') + '\n');
}

function reply(obj) {
  try {
    process.stdout.write(JSON.stringify(obj) + '\n');
  } catch (_) {
    /* stdout closed */
  }
}

function ensureDir(dir, mode) {
  try {
    fs.mkdirSync(dir, { recursive: true, mode: mode || 0o755 });
    if (mode) fs.chmodSync(dir, mode);
  } catch (_) {
    /* ignore */
  }
}

function buildSessionEnv(dbusAddress) {
  const env = Object.assign({}, process.env, {
    DISPLAY,
    HOME: WORKSPACE,
    USER: 'root',
    LOGNAME: 'root',
    XDG_CONFIG_HOME: path.join(WORKSPACE, '.config'),
    XDG_CACHE_HOME: path.join(WORKSPACE, '.cache'),
    XDG_DATA_HOME: path.join(WORKSPACE, '.local', 'share'),
    XDG_STATE_HOME: path.join(WORKSPACE, '.local', 'state'),
    XDG_RUNTIME_DIR: path.join(WORKSPACE, '.run'),
    XDG_DESKTOP_DIR: path.join(WORKSPACE, 'Desktop'),
    XDG_DOWNLOAD_DIR: path.join(WORKSPACE, 'Downloads'),
    XDG_DOCUMENTS_DIR: path.join(WORKSPACE, 'Documents'),
    XDG_PICTURES_DIR: path.join(WORKSPACE, 'Pictures'),
  });
  if (dbusAddress) env.DBUS_SESSION_BUS_ADDRESS = dbusAddress;
  return env;
}

function prepareWorkspace() {
  ensureDir(WORKSPACE, 0o755);
  for (const sub of ['.config', '.cache', '.local/share', '.local/state', 'Desktop', 'Downloads', 'Documents', 'Pictures']) {
    ensureDir(path.join(WORKSPACE, sub), 0o755);
  }
  ensureDir(path.join(WORKSPACE, '.run'), 0o700);
}

async function waitForPath(filePath, timeoutMs) {
  const started = Date.now();
  while (Date.now() - started < timeoutMs) {
    try {
      if (fs.existsSync(filePath)) return true;
    } catch (_) {
      /* retry */
    }
    await sleep(150);
  }
  return false;
}

async function startXvfb() {
  const socket = `/tmp/.X11-unix/X${DISPLAY_NUM}`;
  if (fs.existsSync(socket)) {
    log(`using existing X display ${DISPLAY}`);
    return;
  }
  xvfb = spawn(
    'Xvfb',
    [DISPLAY, '-screen', '0', `${WIDTH}x${HEIGHT}x24`, '-nolisten', 'tcp', '-ac'],
    { stdio: ['ignore', 'ignore', 'pipe'] },
  );
  xvfb.stderr.on('data', (chunk) => log('xvfb: ' + String(chunk).trim()));
  xvfb.on('exit', (code) => {
    if (!shuttingDown) log(`Xvfb exited (${code})`);
    xvfb = null;
  });
  const started = await waitForPath(socket, 8000);
  if (!started) {
    throw makeError('Xvfb did not create the X11 socket in time.', 'xvfb_failed');
  }
  await sleep(250);
}

async function startDbus() {
  return new Promise((resolve, reject) => {
    let settled = false;
    let buffer = '';
    dbus = spawn(
      'dbus-daemon',
      ['--session', '--nofork', '--print-address=1'],
      { env: buildSessionEnv(), stdio: ['ignore', 'pipe', 'pipe'] },
    );
    const timer = setTimeout(() => {
      if (settled) return;
      settled = true;
      reject(makeError('D-Bus session daemon did not report an address in time.', 'dbus_failed'));
    }, 6000);
    dbus.stdout.on('data', (chunk) => {
      buffer += String(chunk);
      const newline = buffer.indexOf('\n');
      if (newline >= 0 && !settled) {
        const address = buffer.slice(0, newline).trim();
        if (address) {
          settled = true;
          clearTimeout(timer);
          resolve(address);
        }
      }
    });
    dbus.stderr.on('data', (chunk) => log('dbus: ' + String(chunk).trim()));
    dbus.on('error', (error) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      reject(makeError('Could not start dbus-daemon: ' + error.message, 'dbus_failed'));
    });
    dbus.on('exit', (code) => {
      if (!settled) {
        settled = true;
        clearTimeout(timer);
        reject(makeError(`dbus-daemon exited early (code ${code}).`, 'dbus_failed'));
      } else if (!shuttingDown) {
        log(`dbus-daemon exited (${code})`);
      }
      dbus = null;
    });
  });
}

function startXfce(sessionEnv) {
  const candidates = ['/usr/bin/xfce4-session', '/usr/bin/startxfce4'];
  let binary = null;
  for (const candidate of candidates) {
    try {
      if (fs.existsSync(candidate)) {
        binary = candidate;
        break;
      }
    } catch (_) {
      /* keep looking */
    }
  }
  if (!binary) {
    throw makeError('XFCE is not installed. Install the Linux Desktop stack first.', 'xfce_missing');
  }
  xfce = spawn(binary, [], {
    env: sessionEnv,
    cwd: WORKSPACE,
    stdio: ['ignore', 'ignore', 'pipe'],
  });
  xfce.stderr.on('data', (chunk) => log('xfce: ' + String(chunk).trim()));
  xfce.on('error', (error) => {
    log('xfce error: ' + error.message);
    if (shuttingDown) return;
    shuttingDown = true;
    reply({
      event: 'fatal',
      error: `XFCE session failed to start: ${error.message}`,
    });
    shutdownAll().finally(() => process.exit(1));
  });
  xfce.on('exit', (code, signal) => {
    const wasCurrent = xfce;
    xfce = null;
    if (shuttingDown) return;
    log(`xfce session exited (code ${code}, signal ${signal})`);
    if (wasCurrent || ready) {
      shuttingDown = true;
      reply({
        event: 'fatal',
        error: `XFCE session exited unexpectedly (code ${code}).`,
      });
      shutdownAll().finally(() => process.exit(0));
    }
  });
}

function runCommand(command, args, options, timeoutMs) {
  return new Promise((resolve, reject) => {
    let stdout = '';
    let stderr = '';
    let settled = false;
    const child = spawn(command, args, options);
    const timer = setTimeout(() => {
      if (settled) return;
      settled = true;
      try {
        child.kill('SIGKILL');
      } catch (_) {
        /* ignore */
      }
      reject(makeError(`${command} timed out.`, 'command_timeout'));
    }, timeoutMs || 15000);
    child.stdout.on('data', (chunk) => {
      stdout += String(chunk);
    });
    child.stderr.on('data', (chunk) => {
      stderr += String(chunk);
    });
    child.on('error', (error) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      reject(makeError(`Could not run ${command}: ${error.message}`, 'command_failed'));
    });
    child.on('close', (code) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolve({ code, stdout, stderr });
    });
  });
}

function displayEnv(dbusAddress) {
  return buildSessionEnv(dbusAddress || (dbus && process.env.DBUS_SESSION_BUS_ADDRESS) || undefined);
}

async function runXdotool(args, timeoutMs) {
  const result = await runCommand(
    'xdotool',
    args,
    { env: displayEnv(), stdio: ['ignore', 'pipe', 'pipe'] },
    timeoutMs || 15000,
  );
  if (result.code !== 0) {
    const detail = (result.stderr || result.stdout || '').trim().slice(0, 300);
    throw makeError(
      `xdotool failed (exit ${result.code})${detail ? ': ' + detail : ''}.`,
      'input_failed',
    );
  }
  return result;
}

function clampCoord(raw, max) {
  const value = Number(raw);
  if (!Number.isFinite(value)) return null;
  return Math.max(0, Math.min(max - 1, Math.round(value)));
}

function mapButton(raw) {
  const value = String(raw || '').trim().toLowerCase();
  if (value === 'right' || value === '3') return 3;
  if (value === 'middle' || value === '2') return 2;
  return 1;
}

const KEY_MAP = {
  enter: 'Return',
  return: 'Return',
  tab: 'Tab',
  escape: 'Escape',
  esc: 'Escape',
  backspace: 'BackSpace',
  delete: 'Delete',
  del: 'Delete',
  arrowup: 'Up',
  up: 'Up',
  arrowdown: 'Down',
  down: 'Down',
  arrowleft: 'Left',
  left: 'Left',
  arrowright: 'Right',
  right: 'Right',
  space: 'space',
  home: 'Home',
  end: 'End',
  pageup: 'Prior',
  pagedown: 'Next',
};

function mapKey(rawKey) {
  const raw = String(rawKey || '');
  if (!raw) throw makeError('key is required.', 'invalid_args');
  const mapped = KEY_MAP[raw.toLowerCase()] || (raw.length === 1 ? raw : null);
  if (!mapped) {
    throw makeError(
      'Unsupported key. Use Enter, Tab, Escape, Backspace, Delete, arrows, Space, Home, End, PageUp, PageDown, or a single character.',
      'invalid_key',
    );
  }
  return mapped;
}

async function screenshot() {
  screenshotCounter += 1;
  const target = SCREENSHOT_PATH.replace('.jpg', `-${screenshotCounter}.jpg`);
  try {
    const result = await runCommand(
      'scrot',
      ['-o', '-z', '-q', '70', target],
      { env: displayEnv(), stdio: ['ignore', 'pipe', 'pipe'] },
      15000,
    );
    if (result.code !== 0) {
      const detail = (result.stderr || result.stdout || '').trim().slice(0, 300);
      throw makeError(`scrot failed (exit ${result.code})${detail ? ': ' + detail : ''}.`, 'screenshot_failed');
    }
    const data = fs.readFileSync(target);
    return {
      mime_type: 'image/jpeg',
      base64: data.toString('base64'),
      width: WIDTH,
      height: HEIGHT,
    };
  } finally {
    try {
      fs.rmSync(target, { force: true });
    } catch (_) {
      /* ignore */
    }
  }
}

async function desktopClick(args) {
  const x = clampCoord(args.x, WIDTH);
  const y = clampCoord(args.y, HEIGHT);
  if (x === null || y === null) throw makeError('x and y are required.', 'invalid_args');
  const button = mapButton(args.button);
  const double = args.double === true || args.double === 'true';
  const command = ['mousemove', '--sync', String(x), String(y)];
  if (double) {
    command.push('click', '--repeat', '2', '--delay', '120', String(button));
  } else {
    command.push('click', String(button));
  }
  await runXdotool(command);
  await sleep(250);
  return { clicked: true, x, y, button, double };
}

async function desktopType(args) {
  const text = String(args.text == null ? '' : args.text).slice(0, MAX_TEXT);
  if (text.length > 0) {
    await runXdotool(['type', '--clearmodifiers', '--delay', '20', '--', text], 30000);
  }
  await sleep(100);
  return { typed: text.length };
}

async function desktopKey(args) {
  const key = mapKey(args.key);
  await runXdotool(['key', '--clearmodifiers', '--', key]);
  await sleep(120);
  return { pressed: String(args.key) };
}

async function desktopScroll(args) {
  let deltaY = Number(args.delta_y != null ? args.delta_y : 600);
  if (!Number.isFinite(deltaY)) deltaY = 600;
  deltaY = Math.max(-3000, Math.min(3000, deltaY));
  const x = clampCoord(args.x != null ? args.x : WIDTH / 2, WIDTH);
  const y = clampCoord(args.y != null ? args.y : HEIGHT / 2, HEIGHT);
  const button = deltaY < 0 ? '4' : '5';
  const clicks = Math.max(1, Math.min(10, Math.round(Math.abs(deltaY) / 100) || 1));
  await runXdotool([
    'mousemove',
    '--sync',
    String(x),
    String(y),
    'click',
    '--repeat',
    String(clicks),
    '--delay',
    '30',
    button,
  ]);
  await sleep(150);
  return { scrolled: deltaY, clicks, x, y };
}

async function desktopDrag(args) {
  const x1 = clampCoord(args.x1, WIDTH);
  const y1 = clampCoord(args.y1, HEIGHT);
  const x2 = clampCoord(args.x2, WIDTH);
  const y2 = clampCoord(args.y2, HEIGHT);
  if (x1 === null || y1 === null || x2 === null || y2 === null) {
    throw makeError('x1, y1, x2, and y2 are required.', 'invalid_args');
  }
  await runXdotool([
    'mousemove',
    '--sync',
    String(x1),
    String(y1),
    'mousedown',
    '1',
    'sleep',
    '0.05',
    'mousemove',
    '--sync',
    String(x2),
    String(y2),
    'sleep',
    '0.05',
    'mouseup',
    '1',
  ]);
  await sleep(150);
  return { dragged: true, x1, y1, x2, y2 };
}

async function desktopLaunch(args) {
  const command = String(args.command == null ? '' : args.command).trim();
  if (!command) throw makeError('command is required for launch.', 'invalid_args');
  if (command.length > 512) throw makeError('command is too long (max 512 characters).', 'invalid_args');
  const child = spawn('/bin/sh', ['-c', 'exec ' + command], {
    env: displayEnv(),
    cwd: WORKSPACE,
    detached: true,
    stdio: 'ignore',
  });
  child.unref();
  await sleep(400);
  return { launched: true, command };
}

function desktopStatus(dbusAddress) {
  return {
    running: true,
    installed: true,
    display: DISPLAY,
    desktop_environment: 'xfce4',
    viewport_width: WIDTH,
    viewport_height: HEIGHT,
    workspace: WORKSPACE,
    session_alive: Boolean(xfce && xfce.exitCode === null && xfce.signalCode === null),
    dbus_connected: Boolean(dbusAddress),
  };
}

async function dispatch(args) {
  const action = String(args.action || 'status').trim().toLowerCase();
  switch (action) {
    case 'status':
      return desktopStatus(process.env.DBUS_SESSION_BUS_ADDRESS || '');
    case 'screenshot':
    case 'desktop_screenshot':
      return screenshot();
    case 'click':
    case 'desktop_click':
      return desktopClick(args);
    case 'type':
    case 'desktop_type':
      return desktopType(args);
    case 'key':
    case 'desktop_key':
      return desktopKey(args);
    case 'scroll':
    case 'desktop_scroll':
      return desktopScroll(args);
    case 'drag':
    case 'desktop_drag':
      return desktopDrag(args);
    case 'launch':
    case 'desktop_launch':
      return desktopLaunch(args);
    case 'close':
      setTimeout(() => {
        shutdownAll().finally(() => process.exit(0));
      }, 50);
      return { closed: true };
    default:
      throw makeError(`Unknown Linux desktop action: ${action}`, 'unknown_action');
  }
}

async function handleLine(line) {
  let request;
  try {
    request = JSON.parse(line);
  } catch (_) {
    reply({ ok: false, code: 'invalid_json', error: 'Invalid JSON request.' });
    return;
  }
  const id = request.id;
  try {
    const data = await dispatch(request);
    reply({ id, ok: true, data });
  } catch (error) {
    reply({
      id,
      ok: false,
      code: (error && error.code) || 'linux_desktop_error',
      error: error && error.message ? error.message : String(error),
    });
  }
}

function terminateChild(child, signal) {
  if (!child) return;
  try {
    if (typeof child.kill === 'function' && child.exitCode === null) {
      child.kill(signal || 'SIGTERM');
    }
  } catch (_) {
    /* ignore */
  }
}

async function cleanupSessionProcesses() {
  // Terminate XFCE components and the D-Bus session daemon. Patterns are
  // bracketed so they never match the cleanup command's own argv, and they
  // only target XFCE/D-Bus processes, never the Account Sandbox browser.
  const cleanup = [
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[x]fce4-session' || true)`,
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[x]fwm4' || true)`,
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[x]fdesktop' || true)`,
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[x]fce4-panel' || true)`,
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[x]fconfd' || true)`,
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[x]fsettingsd' || true)`,
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[x]fce4-notifyd' || true)`,
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[x]fce4-clipman' || true)`,
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[x]fce4-power-manager' || true)`,
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[x]fce4-screensaver' || true)`,
    `(command -v pkill >/dev/null 2>&1 && pkill -TERM -f '[t]umblerd' || true)`,
    `true`,
  ].join('; ');
  await runCommand('/bin/sh', ['-c', cleanup], { stdio: 'ignore' }, 5000).catch(() => {});
}

async function shutdownAll() {
  if (shutdownPromise) return shutdownPromise;
  shuttingDown = true;
  shutdownPromise = (async () => {
    terminateChild(xfce, 'SIGTERM');
    await sleep(400);
    if (xfce && xfce.exitCode === null) terminateChild(xfce, 'SIGKILL');
    xfce = null;
    await cleanupSessionProcesses();
    terminateChild(dbus, 'SIGTERM');
    await sleep(100);
    if (dbus && dbus.exitCode === null) terminateChild(dbus, 'SIGKILL');
    dbus = null;
    terminateChild(xvfb, 'SIGTERM');
    await sleep(150);
    if (xvfb && xvfb.exitCode === null) terminateChild(xvfb, 'SIGKILL');
    xvfb = null;
    try {
      fs.rmSync(`/tmp/.X11-unix/X${DISPLAY_NUM}`, { force: true });
      fs.rmSync(`/tmp/.X${DISPLAY_NUM}-lock`, { force: true });
    } catch (_) {
      /* ignore */
    }
  })();
  return shutdownPromise;
}

async function main() {
  process.on('SIGTERM', () => {
    shutdownAll().finally(() => process.exit(0));
  });
  process.on('SIGINT', () => {
    shutdownAll().finally(() => process.exit(0));
  });
  process.on('uncaughtException', (error) => {
    log('uncaught: ' + (error && error.stack ? error.stack : error));
    reply({ event: 'fatal', error: String(error && error.message ? error.message : error) });
  });
  process.on('unhandledRejection', (error) => {
    log('unhandled: ' + (error && error.stack ? error.stack : error));
  });

  prepareWorkspace();
  await startXvfb();
  let dbusAddress = null;
  try {
    dbusAddress = await startDbus();
    process.env.DBUS_SESSION_BUS_ADDRESS = dbusAddress;
  } catch (error) {
    log('dbus start failed: ' + (error && error.message ? error.message : error));
    await shutdownAll();
    throw error;
  }
  const sessionEnv = buildSessionEnv(dbusAddress);
  startXfce(sessionEnv);
  // Give xfce4-session time to launch xfwm4/xfdesktop and create its socket.
  await sleep(1500);
  if (shuttingDown || !xfce || xfce.exitCode !== null || xfce.signalCode !== null) {
    throw makeError('XFCE session exited during startup.', 'xfce_startup_failed');
  }
  ready = true;
  const rl = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
  rl.on('line', (line) => {
    if (line.trim()) handleLine(line);
  });
  rl.on('close', () => {
    shutdownAll().finally(() => process.exit(0));
  });
  reply({
    event: 'ready',
    display: DISPLAY,
    width: WIDTH,
    height: HEIGHT,
    workspace: WORKSPACE,
    desktop_environment: 'xfce4',
  });
}

main().catch((error) => {
  reply({ event: 'fatal', error: error && error.message ? error.message : String(error) });
  shutdownAll().finally(() => process.exit(1));
});
