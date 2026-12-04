import Keycloak from '/webjars/keycloak-js/26.1.0/lib/keycloak.js';

/**
 * Provides a RFC 4122 v4 crypto.randomUUID fallback for plain HTTP LAN origins
 * where browsers expose crypto.getRandomValues() but omit crypto.randomUUID().
 */
function ensureRandomUuidPolyfill() {
  const cryptoObj = globalThis.crypto;
  if (!cryptoObj || typeof cryptoObj.randomUUID === 'function') {
    return;
  }
  if (typeof cryptoObj.getRandomValues !== 'function') {
    return;
  }
  const randomUUID = () => {
    const bytes = new Uint8Array(16);
    cryptoObj.getRandomValues(bytes);
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    const hex = Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('');
    return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
  };
  try {
    Object.defineProperty(cryptoObj, 'randomUUID', {
      value: randomUUID,
      configurable: true,
      writable: true
    });
  } catch {
    try {
      Object.defineProperty(Object.getPrototypeOf(cryptoObj), 'randomUUID', {
        value: randomUUID,
        configurable: true,
        writable: true
      });
    } catch {
      cryptoObj.randomUUID = randomUUID;
    }
  }
}

ensureRandomUuidPolyfill();

let keycloak = null;
let authConfig = { enabled: true };
let currentProfile = {
  authenticated: false,
  authEnabled: true,
  username: '',
  roles: [],
  maintainer: false,
  readonly: false,
  allow18Limited: false
};

function tokenStorageKey() {
  return `ec_comic_kc_tokens:${authConfig.realm || ''}:${authConfig.clientId || ''}`;
}

function loadStoredTokens() {
  try {
    const raw = sessionStorage.getItem(tokenStorageKey());
    if (!raw) return {};
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed.token === 'string' && typeof parsed.refreshToken === 'string') {
      return {
        token: parsed.token,
        refreshToken: parsed.refreshToken,
        idToken: typeof parsed.idToken === 'string' ? parsed.idToken : undefined,
        timeSkew: typeof parsed.timeSkew === 'number' ? parsed.timeSkew : undefined
      };
    }
  } catch {
    // Ignore corrupted storage entries and re-authenticate cleanly.
  }
  return {};
}

function saveTokens(kc) {
  if (!kc || !kc.token || !kc.refreshToken) return;
  try {
    sessionStorage.setItem(tokenStorageKey(), JSON.stringify({
      token: kc.token,
      refreshToken: kc.refreshToken,
      idToken: kc.idToken || null,
      timeSkew: typeof kc.timeSkew === 'number' ? kc.timeSkew : 0
    }));
  } catch {
    // Ignore storage quota/security errors.
  }
}

function clearTokens() {
  try {
    sessionStorage.removeItem(tokenStorageKey());
  } catch {
    // Ignore storage errors.
  }
}

function ensureGateElement() {
  let gate = document.querySelector('#auth-gate');
  if (!gate) {
    gate = document.createElement('div');
    gate.id = 'auth-gate';
    gate.className = 'auth-gate';
    gate.innerHTML = '<div class="auth-gate-card"><p class="eyebrow">AUTHENTICATION</p><h2>正在驗證登入狀態</h2><p id="auth-gate-message" class="muted">正在連線至 Keycloak 進行身分驗證…</p><div id="auth-gate-actions" class="auth-gate-actions" hidden></div></div>';
    document.body.prepend(gate);
  }
  return gate;
}

function showGateError(title, message, options = {}) {
  const { showHome = false, showLogout = false } = options;
  const gate = ensureGateElement();
  const eyebrow = gate.querySelector('.eyebrow');
  const heading = gate.querySelector('h2');
  const text = gate.querySelector('#auth-gate-message');
  const actions = gate.querySelector('#auth-gate-actions');
  if (eyebrow) eyebrow.textContent = showLogout ? 'ACCESS DENIED' : 'AUTHENTICATION';
  if (heading) heading.textContent = title;
  if (text) {
    text.textContent = message;
    text.className = 'auth-gate-error';
  }
  if (actions) {
    actions.replaceChildren();
    if (showHome) {
      const homeLink = document.createElement('a');
      homeLink.href = '/';
      homeLink.className = 'button secondary';
      homeLink.textContent = '返回首頁';
      actions.append(homeLink);
    }
    if (showLogout) {
      const logoutBtn = document.createElement('button');
      logoutBtn.type = 'button';
      logoutBtn.className = 'button primary';
      logoutBtn.textContent = '登出並切換帳號';
      logoutBtn.addEventListener('click', () => logout());
      actions.append(logoutBtn);
    }
    actions.hidden = actions.children.length === 0;
  }
}

function applyRoleVisibility(profile) {
  document.querySelectorAll('[data-role]').forEach(element => {
    const required = element.dataset.role;
    if (required === 'system-maintainer' && !profile.maintainer) {
      element.remove();
    } else if (required === 'readonly-user' && !profile.readonly) {
      element.remove();
    }
  });
}

function renderUserControl(profile) {
  const topbar = document.querySelector('.topbar');
  if (!topbar) return;

  let container = topbar.querySelector('.topbar-actions');
  if (!container) {
    container = document.createElement('div');
    container.className = 'topbar-actions';
    const existingRight = Array.from(topbar.children).filter(el => !el.classList.contains('brand'));
    existingRight.forEach(el => container.append(el));
    topbar.append(container);
  }

  let userNode = container.querySelector('.auth-user');
  if (!userNode) {
    userNode = document.createElement('span');
    userNode.className = 'auth-user';
    container.append(userNode);
  }

  const label = profile.username || profile.name || '已登入';
  const roleLabel = profile.maintainer ? 'system-maintainer' : 'readonly-user';
  userNode.replaceChildren();

  const roleBadge = document.createElement('span');
  roleBadge.className = `auth-role ${profile.maintainer ? 'role-maintainer' : 'role-readonly'}`;
  roleBadge.textContent = roleLabel;

  const nameBadge = document.createElement('span');
  nameBadge.className = 'auth-username';
  nameBadge.textContent = label;

  const logoutBtn = document.createElement('button');
  logoutBtn.type = 'button';
  logoutBtn.className = 'button small outline auth-logout';
  logoutBtn.textContent = '登出';
  logoutBtn.addEventListener('click', () => logout());

  userNode.append(roleBadge, nameBadge, logoutBtn);
}

async function fetchProfileWithToken(token) {
  const headers = token ? { Authorization: `Bearer ${token}` } : {};
  const response = await fetch('/api/auth/me', { headers, cache: 'no-store' });
  if (!response.ok) {
    throw new Error('無法取得使用者權限資訊');
  }
  return await response.json();
}

async function initializeAuth() {
  ensureGateElement();
  const response = await fetch('/api/auth/config', { cache: 'no-store' });
  if (!response.ok) {
    throw new Error('無法讀取驗證設定');
  }
  authConfig = await response.json();

  if (!authConfig.enabled) {
    currentProfile = {
      authenticated: false,
      authEnabled: false,
      username: 'anonymous',
      roles: [],
      maintainer: true,
      readonly: true,
      allow18Limited: true
    };
    applyRoleVisibility(currentProfile);
    document.body.classList.remove('auth-pending');
    document.querySelector('#auth-gate')?.remove();
    return { enabled: false, authenticated: false, profile: currentProfile };
  }

  keycloak = new Keycloak({
    url: authConfig.url,
    realm: authConfig.realm,
    clientId: authConfig.clientId
  });

  keycloak.onAuthSuccess = () => saveTokens(keycloak);
  keycloak.onAuthRefreshSuccess = () => saveTokens(keycloak);
  keycloak.onAuthRefreshError = () => clearTokens();
  keycloak.onAuthLogout = () => clearTokens();
  keycloak.onTokenExpired = () => {
    keycloak.updateToken(30).then(() => saveTokens(keycloak)).catch(() => {
      clearTokens();
      keycloak.login();
    });
  };

  const stored = loadStoredTokens();
  const authenticated = await keycloak.init({
    onLoad: 'login-required',
    pkceMethod: false,
    checkLoginIframe: false,
    ...stored
  });

  if (!authenticated) {
    clearTokens();
    await keycloak.login();
    return { enabled: true, authenticated: false };
  }

  saveTokens(keycloak);

  currentProfile = await fetchProfileWithToken(keycloak.token);

  if (!currentProfile.maintainer && !currentProfile.readonly) {
    const error = new Error(`帳號「${currentProfile.username || '未知'}」尚未被指派 system-maintainer 或 readonly-user 角色，無法存取本系統。`);
    error.forbidden = true;
    error.showHome = false;
    error.showLogout = true;
    error.title = '無權限存取（403）';
    throw error;
  }

  const requiredPageRole = document.body.dataset.requiredRole || 'any';
  if (requiredPageRole === 'system-maintainer' && !currentProfile.maintainer) {
    const error = new Error('此頁面僅限 system-maintainer 角色存取。');
    error.forbidden = true;
    error.showHome = true;
    error.showLogout = true;
    error.title = '頁面權限不足（403）';
    throw error;
  }

  applyRoleVisibility(currentProfile);
  renderUserControl(currentProfile);
  document.body.classList.remove('auth-pending');
  document.querySelector('#auth-gate')?.remove();

  return { enabled: true, authenticated: true, user: currentProfile };
}

export const authReady = initializeAuth().catch(error => {
  showGateError(
    error?.title || '無法完成登入驗證',
    error?.message || 'Keycloak 初始化失敗，請確認服務狀態與 Client 設定。',
    {
      showHome: Boolean(error?.showHome),
      showLogout: Boolean(error?.showLogout)
    }
  );
  throw error;
});

export function getProfile() {
  return currentProfile;
}

export function isMaintainer() {
  return Boolean(currentProfile.maintainer);
}

export function canView18Limited() {
  return Boolean(currentProfile.allow18Limited);
}

export function hasRole(role) {
  const normalized = role.startsWith('ROLE_') ? role : `ROLE_${role}`;
  return Array.isArray(currentProfile.roles) && currentProfile.roles.includes(normalized);
}

export async function getAccessToken() {
  await authReady;
  if (!authConfig.enabled || !keycloak) {
    return null;
  }
  try {
    const refreshed = await keycloak.updateToken(30);
    if (refreshed) saveTokens(keycloak);
  } catch {
    clearTokens();
    await keycloak.login();
    throw new Error('登入階段已過期，正在重新導向登入頁…');
  }
  return keycloak.token;
}

export async function authFetch(input, init = {}) {
  const token = await getAccessToken();
  const headers = new Headers(init.headers || {});
  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }
  const response = await fetch(input, { ...init, headers });
  if (response.status === 401 && authConfig.enabled && keycloak) {
    try {
      const refreshed = await keycloak.updateToken(-1);
      if (refreshed && keycloak.token) {
        saveTokens(keycloak);
        const retryHeaders = new Headers(init.headers || {});
        retryHeaders.set('Authorization', `Bearer ${keycloak.token}`);
        return await fetch(input, { ...init, headers: retryHeaders });
      }
    } catch {
      clearTokens();
      await keycloak.login();
    }
  }
  return response;
}

export function logout() {
  clearTokens();
  if (keycloak) {
    keycloak.logout({ redirectUri: window.location.origin + '/' });
  }
}

window.ecAuth = { authReady, authFetch, getAccessToken, logout, getProfile, isMaintainer, canView18Limited, hasRole };
