import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { apiClient, configureApiAuth } from '../api/client.js';
import { clearLegacyRecentOrders } from '../utils/recentOrders.js';

const AUTH_STORAGE_KEY = 'tomato_live_auth';

const AuthContext = createContext(null);

function loadStoredAuth() {
  try {
    const raw = window.sessionStorage.getItem(AUTH_STORAGE_KEY);
    if (!raw) {
      return null;
    }
    const parsed = JSON.parse(raw);
    if (!parsed || typeof parsed.accessToken !== 'string' || !parsed.accessToken.trim()) {
      window.sessionStorage.removeItem(AUTH_STORAGE_KEY);
      return null;
    }
    return parsed;
  } catch {
    return null;
  }
}

function saveStoredAuth(session) {
  try {
    if (!session) {
      window.sessionStorage.removeItem(AUTH_STORAGE_KEY);
      return;
    }
    window.sessionStorage.setItem(AUTH_STORAGE_KEY, JSON.stringify(session));
  } catch {
    // Ignore storage quota or privacy-mode errors; keep in-memory state usable.
  }
}

export function AuthProvider({ children }) {
  const [session, setSession] = useState(() => {
    clearLegacyRecentOrders();
    return loadStoredAuth();
  });
  const [authNotice, setAuthNotice] = useState(null);
  const tokenRef = useRef(session?.accessToken || null);
  const unauthorizedHandlerRef = useRef(null);

  // Keep the token ref and axios auth adapter wired synchronously before child effects run,
  // avoiding unauthenticated 401 races on initial page refresh with a stored session.
  tokenRef.current = session?.accessToken || null;

  const logout = useCallback((notice = null) => {
    clearLegacyRecentOrders();
    tokenRef.current = null;
    setSession(null);
    saveStoredAuth(null);
    setAuthNotice(notice);
  }, []);

  const handleAuthExpired = useCallback(
    (message = 'Your session has expired or is invalid. Please sign in again.') => {
      logout(message);
    },
    [logout]
  );

  unauthorizedHandlerRef.current = handleAuthExpired;
  const authConfiguredRef = useRef(false);
  if (!authConfiguredRef.current) {
    configureApiAuth({
      getToken: () => tokenRef.current,
      onUnauthorized: (message) => unauthorizedHandlerRef.current?.(message),
    });
    authConfiguredRef.current = true;
  }

  const login = useCallback(async (email, password) => {
    const response = await apiClient.post('/api/auth/login', {
      email: email.trim(),
      password,
    });
    const data = response.data;
    if (!data || typeof data.accessToken !== 'string' || !data.accessToken.trim()) {
      throw new Error('Unexpected authentication response from server.');
    }
    const nextSession = {
      accessToken: data.accessToken,
      tokenType: data.tokenType || 'Bearer',
      userId: data.userId,
      name: data.name,
      email: data.email,
      role: data.role,
    };
    clearLegacyRecentOrders();
    tokenRef.current = nextSession.accessToken;
    setSession(nextSession);
    saveStoredAuth(nextSession);
    setAuthNotice(null);
    return nextSession;
  }, []);

  useEffect(() => {
    configureApiAuth({
      getToken: () => tokenRef.current,
      onUnauthorized: (message) => unauthorizedHandlerRef.current?.(message),
    });
  }, []);

  const value = useMemo(
    () => ({
      session,
      user: session
        ? {
            userId: session.userId,
            name: session.name,
            email: session.email,
            role: session.role,
          }
        : null,
      accessToken: session?.accessToken || null,
      isAuthenticated: Boolean(session?.accessToken),
      authNotice,
      clearAuthNotice: () => setAuthNotice(null),
      login,
      logout,
      handleAuthExpired,
    }),
    [session, authNotice, login, logout, handleAuthExpired]
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth() {
  const ctx = useContext(AuthContext);
  if (!ctx) {
    throw new Error('useAuth must be used inside AuthProvider.');
  }
  return ctx;
}
