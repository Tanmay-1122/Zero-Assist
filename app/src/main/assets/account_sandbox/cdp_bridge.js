'use strict';

/*
 * Zero-Assist account sandbox CDP helper.
 *
 * Runs inside the account-only PRoot invocation (the profile is mounted at
 * /account). It starts Xvfb on :1 and a headed Chromium with
 * --remote-debugging-pipe so Chromium's DevTools protocol is never exposed on
 * a TCP port. The Android app talks to this process with newline-delimited JSON
 * on stdin/stdout.
 */

const { spawn } = require('child_process');
const fs = require('fs');
const readline = require('readline');

const DISPLAY = process.env.ZC_ACCOUNT_DISPLAY || ':1';
const DISPLAY_NUM = DISPLAY.replace(/^:/, '').split('.')[0] || '1';
const WIDTH = 1440;
const HEIGHT = 900;
const PROFILE_DIR = process.env.ZC_ACCOUNT_PROFILE || '/account/chromium';
const MAX_TEXT = 8000;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

let xvfb = null;
let chromium = null;
let nextCdpId = 1;
let sessionId = null;
let targetId = null;
let cdpPending = new Map();
let cdpBuffer = Buffer.alloc(0);
let shuttingDown = false;
let currentAllowlist = normalizeAllowlist(process.env.ZC_ACCOUNT_ALLOWED_DOMAINS || '');
let lastBlockedUrl = '';

function makeError(message, code) {
  const error = new Error(message);
  error.code = code || 'account_sandbox_error';
  return error;
}

function normalizeAllowlist(raw) {
  return String(raw || '')
    .split(/[,\n]/)
    .map((entry) => entry.trim().replace(/^\.+/, '').toLowerCase())
    .filter(Boolean);
}

function setAllowlist(raw) {
  if (raw === undefined || raw === null) return;
  currentAllowlist = normalizeAllowlist(raw);
}

function isHostAllowed(rawUrl) {
  let parsed;
  try {
    parsed = new URL(String(rawUrl || ''));
  } catch (_) {
    return false;
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return false;
  if (currentAllowlist.length === 0) return false;
  const host = parsed.hostname.toLowerCase();
  return currentAllowlist.some((domain) => host === domain || host.endsWith('.' + domain));
}

function enforceAllowedUrl(rawUrl) {
  let parsed;
  try {
    parsed = new URL(String(rawUrl || ''));
  } catch (_) {
    throw makeError('Invalid URL. Provide an absolute http(s) URL.', 'invalid_url');
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw makeError('Only http(s) URLs are allowed in the account sandbox.', 'invalid_url');
  }
  if (!isHostAllowed(parsed.toString())) {
    throw makeError(
      `Navigation blocked by the account sandbox allowlist: ${parsed.hostname}. Add the domain in Account Sandbox settings.`,
      'domain_blocked',
    );
  }
  return parsed.toString();
}

async function guardUnexpectedNavigation() {
  try {
    const href = await evaluate('location.href');
    if (typeof href !== 'string') return;
    if (href.startsWith('about:') || href.startsWith('data:') || href.startsWith('blob:')) return;
    if (!isHostAllowed(href)) {
      lastBlockedUrl = href;
      await cdpSend('Page.navigate', { url: 'about:blank' }, sessionId, 5000).catch(() => {});
      throw makeError(
        `Navigation blocked by the account sandbox allowlist: ${href}. Add the domain in Account Sandbox settings.`,
        'domain_blocked',
      );
    }
  } catch (error) {
    if (error && error.code === 'domain_blocked') throw error;
  }
}

function log(...args) {
  process.stderr.write('[account-cdp] ' + args.join(' ') + '\n');
}

function reply(obj) {
  try {
    process.stdout.write(JSON.stringify(obj) + '\n');
  } catch (_) {
    /* stdout closed */
  }
}

function findChromium() {
  const candidates = [
    '/usr/bin/chromium-browser',
    '/usr/bin/chromium',
    '/usr/lib/chromium/chromium',
  ];
  for (const candidate of candidates) {
    try {
      if (fs.existsSync(candidate)) return candidate;
    } catch (_) {
      /* keep looking */
    }
  }
  throw new Error('Chromium is not installed. Install the GUI/browser stack first.');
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
  const ready = await waitForPath(socket, 8000);
  if (!ready) {
    throw new Error('Xvfb did not create the X11 socket in time.');
  }
  await sleep(250);
}

function startChromium() {
  const binary = findChromium();
  fs.mkdirSync(PROFILE_DIR, { recursive: true });
  // Clean up stale singleton files left by an ungraceful shutdown; the Kotlin
  // supervisor guarantees only one Chromium instance uses this profile.
  for (const name of ['SingletonLock', 'SingletonCookie', 'SingletonSocket']) {
    try {
      fs.rmSync(PROFILE_DIR + '/' + name, { force: true });
    } catch (_) {
      /* ignore */
    }
  }
  fs.mkdirSync('/account/tmp', { recursive: true });
  fs.mkdirSync('/account/config', { recursive: true });
  fs.mkdirSync('/account/cache', { recursive: true });
  const args = [
    '--remote-debugging-pipe',
    '--no-sandbox',
    '--disable-dev-shm-usage',
    '--disable-gpu',
    '--password-store=basic',
    '--no-first-run',
    '--no-default-browser-check',
    '--disable-features=Translate,MediaRouter,OptimizationHints',
    '--window-size=' + WIDTH + ',' + HEIGHT,
    '--window-position=0,0',
    '--user-data-dir=' + PROFILE_DIR,
    '--lang=en-US',
    'about:blank',
  ];
  chromium = spawn(binary, args, {
    stdio: ['ignore', 'pipe', 'pipe', 'pipe', 'pipe'],
    env: Object.assign({}, process.env, {
      DISPLAY,
      TMPDIR: '/account/tmp',
      XDG_CONFIG_HOME: '/account/config',
      XDG_CACHE_HOME: '/account/cache',
    }),
  });
  chromium.stdout.on('data', (chunk) => {
    const text = String(chunk).trim();
    if (text) log('chromium: ' + text);
  });
  chromium.stderr.on('data', (chunk) => {
    const text = String(chunk).trim();
    if (text) log('chromium: ' + text);
  });
  chromium.on('exit', (code, signal) => {
    log(`chromium exited (${code}/${signal})`);
    for (const pending of cdpPending.values()) {
      try {
        pending.reject(new Error('Chromium exited'));
      } catch (_) {
        /* ignore */
      }
    }
    cdpPending = new Map();
    chromium = null;
    if (!shuttingDown) {
      reply({ event: 'fatal', error: 'Chromium exited unexpectedly.' });
    }
  });
  chromium.stdio[4].on('data', (chunk) => {
    cdpBuffer = Buffer.concat([cdpBuffer, chunk]);
    let index;
    while ((index = cdpBuffer.indexOf(0)) !== -1) {
      const raw = cdpBuffer.subarray(0, index).toString('utf8');
      cdpBuffer = cdpBuffer.subarray(index + 1);
      if (raw.trim()) handleCdpMessage(raw);
    }
  });
  chromium.stdio[3].on('error', (error) => log('cdp write error: ' + error.message));
}

function handleCdpMessage(raw) {
  let message;
  try {
    message = JSON.parse(raw);
  } catch (_) {
    return;
  }
  if (message.id && cdpPending.has(message.id)) {
    const pending = cdpPending.get(message.id);
    cdpPending.delete(message.id);
    if (message.error) {
      pending.reject(makeError(message.error.message || 'CDP command failed', 'cdp_error'));
    } else {
      pending.resolve(message.result || {});
    }
    return;
  }
  if (message.method === 'Page.frameNavigated' && sessionId) {
    const frame = message.params && message.params.frame;
    if (frame && !frame.parentId && typeof frame.url === 'string') {
      const url = frame.url;
      if (
        (url.startsWith('http:') || url.startsWith('https:')) &&
        !isHostAllowed(url)
      ) {
        lastBlockedUrl = url;
        cdpSend('Page.navigate', { url: 'about:blank' }, sessionId, 5000).catch(() => {});
      }
    }
  }
}

function cdpSend(method, params, cdpSessionId, timeoutMs) {
  return new Promise((resolve, reject) => {
    if (!chromium || !chromium.stdio[3] || chromium.stdio[3].destroyed) {
      reject(new Error('Chromium is not running.'));
      return;
    }
    const id = nextCdpId++;
    const message = { id, method, params: params || {} };
    if (cdpSessionId) message.sessionId = cdpSessionId;
    const timeout = setTimeout(() => {
      if (cdpPending.has(id)) {
        cdpPending.delete(id);
        reject(new Error(`CDP ${method} timed out`));
      }
    }, timeoutMs || 30000);
    cdpPending.set(id, {
      resolve: (value) => {
        clearTimeout(timeout);
        resolve(value);
      },
      reject: (error) => {
        clearTimeout(timeout);
        reject(error);
      },
    });
    try {
      chromium.stdio[3].write(JSON.stringify(message) + '\0');
    } catch (error) {
      clearTimeout(timeout);
      cdpPending.delete(id);
      reject(error);
    }
  });
}

async function initializeBrowser() {
  let lastError = null;
  for (let attempt = 0; attempt < 6; attempt++) {
    try {
      await cdpSend('Target.getTargets', {}, null, 45000);
      lastError = null;
      break;
    } catch (error) {
      lastError = error;
      await sleep(500);
    }
  }
  if (lastError) throw lastError;

  const { targetInfos } = await cdpSend('Target.getTargets', {}, null, 15000);
  const pages = (targetInfos || []).filter((target) => target.type === 'page');
  if (pages.length > 0) {
    targetId = pages[0].targetId;
  } else {
    const created = await cdpSend('Target.createTarget', { url: 'about:blank' }, null, 15000);
    targetId = created.targetId;
  }
  const attached = await cdpSend(
    'Target.attachToTarget',
    { targetId, flatten: true },
    null,
    15000,
  );
  sessionId = attached.sessionId;
  try {
    await cdpSend('Page.enable', {}, sessionId, 15000);
    await cdpSend('Runtime.enable', {}, sessionId, 15000);
    await cdpSend('Network.enable', {}, sessionId, 15000);
  } catch (error) {
    log('CDP domain enable failed: ' + (error && error.message ? error.message : error));
  }
}

async function evaluate(expression, timeoutMs) {
  const result = await cdpSend(
    'Runtime.evaluate',
    {
      expression,
      returnByValue: true,
      awaitPromise: true,
      userGesture: true,
    },
    sessionId,
    timeoutMs || 20000,
  );
  if (result.exceptionDetails) {
    const details = result.exceptionDetails;
    const text = details.text || (details.exception && details.exception.description) || 'Script error';
    throw new Error(text);
  }
  return result.result ? result.result.value : undefined;
}

function detectChallenge(url, text) {
  const safeUrl = String(url || '');
  const safeText = String(text || '');
  const urlPattern =
    /(?:instagram\.com\/(?:accounts\/login|challenge|checkpoint|two_factor)|facebook\.com\/(?:login|checkpoint)|\/(?:login|signin|sign-in|challenge|checkpoint|two[-_]?factor|2fa)(?:[/?#]|$))/i;
  const textPattern =
    /(?:two[- ]factor|security code|confirm it'?s you|verify your (?:identity|account|login)|enter the (?:6[- ]digit )?code|checkpoint|suspicious login|unusual activity|we suspect automated|help us confirm|account has been (?:temporarily )?(?:locked|restricted))/i;
  if (urlPattern.test(safeUrl)) {
    return { challenge: true, reason: 'Login, 2FA, or checkpoint URL detected.' };
  }
  if (textPattern.test(safeText)) {
    return { challenge: true, reason: 'A login, 2FA, or verification challenge is visible on the page.' };
  }
  return { challenge: false, reason: '' };
}

async function pageState() {
  const value = await evaluate(
    '(() => ({ url: location.href, title: document.title || "", text: ((document.body && document.body.innerText) || "").slice(0, 4000) }))()',
  );
  const challenge = detectChallenge(value && value.url, value && value.text);
  return {
    url: (value && value.url) || '',
    title: (value && value.title) || '',
    challenge: challenge.challenge,
    challenge_reason: challenge.reason,
    blocked_navigation: lastBlockedUrl || '',
    display: DISPLAY,
    viewport: { width: WIDTH, height: HEIGHT },
  };
}

async function waitForLoad(timeoutMs) {
  const started = Date.now();
  const limit = timeoutMs || 15000;
  while (Date.now() - started < limit) {
    try {
      const state = await evaluate('document.readyState');
      if (state === 'complete') return;
    } catch (_) {
      /* page may be navigating */
    }
    await sleep(250);
  }
}

function requireSession() {
  if (!sessionId || !chromium) {
    throw makeError(
      'Browser session is not ready. Start the account sandbox first.',
      'not_running',
    );
  }
}

async function navigate(rawUrl) {
  requireSession();
  lastBlockedUrl = '';
  const url = enforceAllowedUrl(String(rawUrl || '').trim());
  const result = await cdpSend('Page.navigate', { url }, sessionId, 30000);
  if (result.errorText) {
    throw makeError('Navigation failed: ' + result.errorText, 'navigation_failed');
  }
  await sleep(400);
  await waitForLoad(15000);
  await sleep(400);
  if (lastBlockedUrl) {
    const blocked = lastBlockedUrl;
    lastBlockedUrl = '';
    throw makeError(
      `Navigation blocked by the account sandbox allowlist: ${blocked}. Add the domain in Account Sandbox settings.`,
      'domain_blocked',
    );
  }
  return pageState();
}

const SNAPSHOT_SCRIPT = `(() => {
  let maxRef = 0;
  for (const el of document.querySelectorAll('[data-zc-ref]')) {
    const m = /^e(\\d+)$/.exec(el.getAttribute('data-zc-ref') || '');
    if (m) maxRef = Math.max(maxRef, Number(m[1]));
  }
  const selector = 'a[href],button,input,textarea,select,[role="button"],[role="link"],[role="textbox"],[contenteditable="true"],[tabindex]:not([tabindex="-1"])';
  const all = Array.from(document.querySelectorAll(selector));
  const seen = new Set();
  const elements = [];
  for (const el of all) {
    if (seen.has(el)) continue;
    seen.add(el);
    const rect = el.getBoundingClientRect();
    const style = window.getComputedStyle(el);
    const visible = rect.width > 1 && rect.height > 1 && style.visibility !== 'hidden' && style.display !== 'none' && Number(style.opacity || 1) > 0;
    if (!visible) continue;
    let ref = el.getAttribute('data-zc-ref');
    if (!ref) {
      ref = 'e' + (++maxRef);
      el.setAttribute('data-zc-ref', ref);
    }
    const rawLabel = el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('title') || el.innerText || el.value || el.name || '';
    const label = String(rawLabel).replace(/\\s+/g, ' ').trim().slice(0, 180);
    const entry = {
      ref,
      tag: el.tagName.toLowerCase(),
      type: String(el.getAttribute('type') || ''),
      role: String(el.getAttribute('role') || ''),
      label,
      value: String(el.value || '').slice(0, 120),
      href: el.href ? String(el.href).slice(0, 300) : '',
      x: Math.round(rect.left),
      y: Math.round(rect.top),
      w: Math.round(rect.width),
      h: Math.round(rect.height),
    };
    elements.push(entry);
    if (elements.length >= 250) break;
  }
  const bodyText = ((document.body && document.body.innerText) || '')
    .replace(/\\n{3,}/g, '\\n\\n')
    .slice(0, ${MAX_TEXT});
  return { url: location.href, title: document.title || '', text: bodyText, elements };
})()`;

async function snapshot() {
  requireSession();
  const data = await evaluate(SNAPSHOT_SCRIPT, 30000);
  const challenge = detectChallenge(data && data.url, data && data.text);
  return Object.assign({}, data, {
    challenge: challenge.challenge,
    challenge_reason: challenge.reason,
  });
}

function selectorFor(args) {
  if (args.ref) {
    const ref = String(args.ref);
    if (!/^e\d+$/.test(ref)) throw new Error('Invalid element ref. Use a ref from snapshot.');
    return `[data-zc-ref="${ref}"]`;
  }
  if (args.selector) {
    return String(args.selector);
  }
  throw new Error('Provide either ref (from snapshot) or selector.');
}

async function elementInfo(selector) {
  const expr = `(() => {
    const el = document.querySelector(${JSON.stringify(selector)});
    if (!el) return null;
    el.scrollIntoView({ block: 'center', inline: 'center' });
    const rect = el.getBoundingClientRect();
    const text = (el.innerText || el.getAttribute('aria-label') || el.getAttribute('title') || el.value || '').replace(/\\s+/g, ' ').trim().slice(0, 200);
    return {
      text,
      tag: el.tagName.toLowerCase(),
      x: rect.left + rect.width / 2,
      y: rect.top + rect.height / 2,
      url: location.href
    };
  })()`;
  return evaluate(expr);
}

const SENSITIVE_ACTION = /\b(send|post|share|publish|delete|remove|buy|pay|purchase|follow|unfollow|block|report|order|checkout|transfer|comment|reply|like|save|accept|decline|confirm payment)\b/i;

async function activeElementSendContext() {
  const value = await evaluate(`(() => {
    const el = document.activeElement;
    if (!el) return null;
    const tag = el.tagName ? el.tagName.toLowerCase() : '';
    const type = String(el.getAttribute && el.getAttribute('type') || '').toLowerCase();
    const label = String(
      (el.getAttribute && (el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('data-placeholder') || el.getAttribute('name'))) || ''
    ).replace(/\\s+/g, ' ').trim().slice(0, 160);
    const inMessaging = !!(el.closest && el.closest(
      '[role="dialog"], form, [aria-label*="message" i], [aria-label*="chat" i], [aria-label*="comment" i], [data-pagelet*="Chat" i]'
    ));
    return { tag, type, label, inMessaging };
  })()`);
  if (!value) return null;
  if (value.type === 'password') return null;
  const editable = value.tag === 'textarea' || value.tag === 'input' || value.tag === 'select';
  if (!editable && !value.inMessaging) return null;
  const labelLooksLikeComposer = /message|dm|chat|comment|reply|send|caption/i.test(value.label || '');
  if (value.inMessaging || labelLooksLikeComposer) return value;
  return null;
}

async function mouseClick(x, y) {
  await cdpSend('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y }, sessionId, 10000);
  await cdpSend(
    'Input.dispatchMouseEvent',
    { type: 'mousePressed', x, y, button: 'left', clickCount: 1 },
    sessionId,
    10000,
  );
  await cdpSend(
    'Input.dispatchMouseEvent',
    { type: 'mouseReleased', x, y, button: 'left', clickCount: 1 },
    sessionId,
    10000,
  );
}

async function click(args) {
  requireSession();
  const selector = selectorFor(args);
  const info = await elementInfo(selector);
  if (!info) throw makeError('Element not found. Take a fresh snapshot and use a current ref.', 'element_not_found');
  if (info.href && /^https?:/i.test(info.href) && !isHostAllowed(info.href)) {
    throw makeError(
      `Link target is outside the account sandbox allowlist: ${info.href}. Add the domain in Account Sandbox settings.`,
      'domain_blocked',
    );
  }
  if (!args.confirmed && SENSITIVE_ACTION.test(info.text || '')) {
    return {
      clicked: false,
      requires_confirmation: true,
      element_text: info.text,
      url: info.url,
      message:
        'This control looks like a send/post/delete/follow/payment action. Confirm the exact recipient and content with the user, then call again with confirmed=true.',
    };
  }
  lastBlockedUrl = '';
  await mouseClick(info.x, info.y);
  await sleep(700);
  if (lastBlockedUrl) {
    const blocked = lastBlockedUrl;
    lastBlockedUrl = '';
    throw makeError(
      `Navigation blocked by the account sandbox allowlist: ${blocked}. Add the domain in Account Sandbox settings.`,
      'domain_blocked',
    );
  }
  return Object.assign({ clicked: true, element_text: info.text }, await pageState());
}

async function fill(args) {
  requireSession();
  const selector = selectorFor(args);
  const text = String(args.text == null ? '' : args.text);
  const ok = await evaluate(`(() => {
    const el = document.querySelector(${JSON.stringify(selector)});
    if (!el) return false;
    el.scrollIntoView({ block: 'center' });
    el.focus();
    if ('value' in el) {
      const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      const setter = Object.getOwnPropertyDescriptor(proto, 'value') && Object.getOwnPropertyDescriptor(proto, 'value').set;
      if (setter) setter.call(el, '');
      else el.value = '';
      el.dispatchEvent(new Event('input', { bubbles: true }));
    } else if (el.isContentEditable) {
      el.textContent = '';
      el.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'deleteContentBackward' }));
    }
    return true;
  })()`);
  if (!ok) throw new Error('Element not found. Take a fresh snapshot and use a current ref.');
  if (text.length > 0) {
    await cdpSend('Input.insertText', { text }, sessionId, 20000);
  }
  await sleep(250);
  return Object.assign({ filled: true }, await pageState());
}

async function typeText(args) {
  requireSession();
  const text = String(args.text == null ? '' : args.text);
  if (args.ref || args.selector) {
    const selector = selectorFor(args);
    const ok = await evaluate(`(() => {
      const el = document.querySelector(${JSON.stringify(selector)});
      if (!el) return false;
      el.scrollIntoView({ block: 'center' });
      el.focus();
      return true;
    })()`);
    if (!ok) throw new Error('Element not found. Take a fresh snapshot and use a current ref.');
  }
  if (text.length > 0) {
    await cdpSend('Input.insertText', { text }, sessionId, 20000);
  }
  await sleep(200);
  return Object.assign({ typed: text.length }, await pageState());
}

const KEY_DEFINITIONS = {
  Enter: { key: 'Enter', code: 'Enter', vk: 13, text: '\r' },
  Tab: { key: 'Tab', code: 'Tab', vk: 9 },
  Escape: { key: 'Escape', code: 'Escape', vk: 27 },
  Backspace: { key: 'Backspace', code: 'Backspace', vk: 8 },
  Delete: { key: 'Delete', code: 'Delete', vk: 46 },
  ArrowUp: { key: 'ArrowUp', code: 'ArrowUp', vk: 38 },
  ArrowDown: { key: 'ArrowDown', code: 'ArrowDown', vk: 40 },
  ArrowLeft: { key: 'ArrowLeft', code: 'ArrowLeft', vk: 37 },
  ArrowRight: { key: 'ArrowRight', code: 'ArrowRight', vk: 39 },
  Space: { key: ' ', code: 'Space', vk: 32, text: ' ' },
};

async function press(args) {
  requireSession();
  const rawKey = String(args.key || '');
  const def = KEY_DEFINITIONS[rawKey] || KEY_DEFINITIONS[rawKey.charAt(0).toUpperCase() + rawKey.slice(1)];
  if (!def) {
    if (rawKey.length === 1) {
      await cdpSend('Input.insertText', { text: rawKey }, sessionId, 10000);
      await sleep(150);
      return Object.assign({ pressed: rawKey }, await pageState());
    }
    throw new Error('Unsupported key. Use Enter, Tab, Escape, Backspace, Delete, arrows, Space, or a single character.');
  }
  if (def.key === 'Enter' && !args.confirmed) {
    const composer = await activeElementSendContext();
    if (composer) {
      return {
        pressed: false,
        requires_confirmation: true,
        active_element: composer.label || composer.tag,
        message:
          'Pressing Enter in this message/comment composer would send content. Show the exact recipient and content to the user, get explicit confirmation, then call again with confirmed=true.',
      };
    }
  }
  const down = {
    type: 'keyDown',
    key: def.key,
    code: def.code,
    windowsVirtualKeyCode: def.vk,
    nativeVirtualKeyCode: def.vk,
  };
  if (def.text) down.text = def.text;
  await cdpSend('Input.dispatchKeyEvent', down, sessionId, 10000);
  await cdpSend(
    'Input.dispatchKeyEvent',
    {
      type: 'keyUp',
      key: def.key,
      code: def.code,
      windowsVirtualKeyCode: def.vk,
      nativeVirtualKeyCode: def.vk,
    },
    sessionId,
    10000,
  );
  await sleep(300);
  return Object.assign({ pressed: rawKey }, await pageState());
}

async function scroll(args) {
  requireSession();
  let deltaY = Number(args.delta_y != null ? args.delta_y : 600);
  if (!Number.isFinite(deltaY)) deltaY = 600;
  deltaY = Math.max(-3000, Math.min(3000, deltaY));
  const x = Number(args.x != null ? args.x : WIDTH / 2);
  const y = Number(args.y != null ? args.y : HEIGHT / 2);
  await cdpSend(
    'Input.dispatchMouseEvent',
    { type: 'mouseWheel', x, y, deltaX: 0, deltaY },
    sessionId,
    10000,
  );
  await sleep(500);
  return Object.assign({ scrolled: deltaY }, await pageState());
}

async function screenshot() {
  requireSession();
  const result = await cdpSend(
    'Page.captureScreenshot',
    { format: 'jpeg', quality: 70, captureBeyondViewport: false },
    sessionId,
    30000,
  );
  return {
    mime_type: 'image/jpeg',
    base64: result.data,
    width: WIDTH,
    height: HEIGHT,
  };
}

async function getText(args) {
  requireSession();
  const selector = args.selector ? String(args.selector) : null;
  const value = selector
    ? await evaluate(`(() => { const el = document.querySelector(${JSON.stringify(selector)}); return el ? (el.innerText || el.value || '') : ''; })()`)
    : await evaluate('((document.body && document.body.innerText) || "")');
  const text = String(value || '').slice(0, 12000);
  const challenge = detectChallenge(await evaluate('location.href'), text);
  return { text, challenge: challenge.challenge, challenge_reason: challenge.reason };
}

async function historyAction(action) {
  requireSession();
  if (action === 'back') {
    await evaluate('history.back()');
  } else if (action === 'forward') {
    await evaluate('history.forward()');
  } else if (action === 'reload') {
    await evaluate('location.reload()');
  }
  await sleep(700);
  await waitForLoad(15000);
  await sleep(300);
  return pageState();
}

async function desktopClick(args) {
  requireSession();
  // Accept both the tool schema names (click/key/screenshot) and the legacy
  // desktop_* names used by earlier clients.
  const action = String(args.action || '');
  if (action === 'screenshot' || action === 'desktop_screenshot') {
    return screenshot();
  }
  if (action === 'type' || action === 'desktop_type') {
    return typeText({ text: args.text });
  }
  if (action === 'key' || action === 'desktop_key') {
    return press({ key: args.key, confirmed: args.confirmed });
  }
  if (action === 'scroll' || action === 'desktop_scroll') {
    return scroll(args);
  }
  const x = Number(args.x);
  const y = Number(args.y);
  if (!Number.isFinite(x) || !Number.isFinite(y)) throw makeError('x and y are required.', 'invalid_args');
  const clampedX = Math.max(0, Math.min(WIDTH - 1, x));
  const clampedY = Math.max(0, Math.min(HEIGHT - 1, y));
  if (!args.confirmed) {
    const label = await evaluate(`(() => {
      const el = document.elementFromPoint(${clampedX}, ${clampedY});
      if (!el) return '';
      const target = el.closest && (el.closest('button, [role="button"], a, [role="link"]') || el);
      return String(target.innerText || target.getAttribute('aria-label') || target.getAttribute('title') || '').replace(/\\s+/g, ' ').trim().slice(0, 180);
    })()`);
    if (SENSITIVE_ACTION.test(String(label || ''))) {
      return {
        clicked: false,
        requires_confirmation: true,
        element_text: label,
        message:
          'This click target looks like a send/post/delete/follow/payment action. Confirm the exact recipient and content with the user, then call again with confirmed=true.',
      };
    }
  }
  lastBlockedUrl = '';
  await mouseClick(clampedX, clampedY);
  await sleep(300);
  if (lastBlockedUrl) {
    const blocked = lastBlockedUrl;
    lastBlockedUrl = '';
    throw makeError(
      `Navigation blocked by the account sandbox allowlist: ${blocked}. Add the domain in Account Sandbox settings.`,
      'domain_blocked',
    );
  }
  return pageState();
}

async function desktopScroll(args) {
  return scroll(args);
}

async function resetBrowserSession() {
  sessionId = null;
  targetId = null;
}

async function closeBrowser() {
  shuttingDown = true;
  try {
    if (chromium) {
      try {
        await cdpSend('Browser.close', {}, null, 2000);
      } catch (_) {
        /* ignore */
      }
      try {
        if (typeof chromium.kill === 'function') chromium.kill('SIGTERM');
      } catch (_) {
        /* ignore */
      }
    }
  } finally {
    if (xvfb) {
      try {
        if (typeof xvfb.kill === 'function') xvfb.kill('SIGTERM');
      } catch (_) {
        /* ignore */
      }
    }
  }
}

async function dispatch(args) {
  const action = String(args.action || '');
  switch (action) {
    case 'status': {
      if (!sessionId) {
        return { running: true, installed: true, url: '', title: '', challenge: false, display: DISPLAY, viewport: { width: WIDTH, height: HEIGHT }, profile_dir: PROFILE_DIR };
      }
      return Object.assign({ running: true, installed: true, profile_dir: PROFILE_DIR }, await pageState());
    }
    case 'set_allowlist': {
      setAllowlist(args.allowed_domains);
      return { allowlist: currentAllowlist };
    }
    case 'navigate':
      return navigate(args.url);
    case 'snapshot':
      return snapshot();
    case 'click':
      if (!args.ref && !args.selector) return desktopClick(args);
      return click(args);
    case 'fill':
      return fill(args);
    case 'type':
      if (!args.ref && !args.selector) return desktopClick({ action: 'type', text: args.text });
      return typeText(args);
    case 'press':
      return press(args);
    case 'scroll':
      return scroll(args);
    case 'screenshot':
      return screenshot();
    case 'desktop_screenshot':
      return screenshot();
    case 'desktop_click':
    case 'key':
    case 'desktop_key':
    case 'desktop_type':
    case 'desktop_scroll':
      return desktopClick(args);
    case 'get_text':
      return getText(args);
    case 'back':
    case 'forward':
    case 'reload':
      return historyAction(action);
    case 'wait': {
      const ms = Math.max(0, Math.min(15000, Number(args.ms || 1000)));
      await sleep(ms);
      return pageState();
    }
    case 'close':
      await closeBrowser();
      setTimeout(() => process.exit(0), 100);
      return { closed: true };
    default:
      throw makeError(`Unknown account browser action: ${action}`, 'unknown_action');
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
    setAllowlist(request.allowed_domains);
    const data = await dispatch(request);
    reply({ id, ok: true, data });
  } catch (error) {
    reply({
      id,
      ok: false,
      code: (error && error.code) || 'account_sandbox_error',
      error: error && error.message ? error.message : String(error),
    });
  }
}

async function main() {
  process.on('SIGTERM', () => {
    closeBrowser().finally(() => process.exit(0));
  });
  process.on('SIGINT', () => {
    closeBrowser().finally(() => process.exit(0));
  });
  process.on('uncaughtException', (error) => {
    log('uncaught: ' + (error && error.stack ? error.stack : error));
    reply({ event: 'fatal', error: String(error && error.message ? error.message : error) });
  });
  process.on('unhandledRejection', (error) => {
    log('unhandled: ' + (error && error.stack ? error.stack : error));
  });

  await startXvfb();
  startChromium();
  await initializeBrowser();
  const rl = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
  rl.on('line', (line) => {
    if (line.trim()) handleLine(line);
  });
  rl.on('close', () => {
    closeBrowser().finally(() => process.exit(0));
  });
  reply({
    event: 'ready',
    display: DISPLAY,
    width: WIDTH,
    height: HEIGHT,
    profile_dir: PROFILE_DIR,
  });
}

main().catch((error) => {
  reply({ event: 'fatal', error: error && error.message ? error.message : String(error) });
  closeBrowser().finally(() => process.exit(1));
});
