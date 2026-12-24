const LEGACY_STORAGE_KEY = 'tomato_live_recent_orders';
const STORAGE_KEY_PREFIX = 'tomato_live_recent_orders:';
const MAX_RECENT_ORDERS = 25;

function getScopedStorageKey(userId) {
  if (typeof userId !== 'string') {
    return null;
  }
  const trimmed = userId.trim();
  if (!trimmed) {
    return null;
  }
  return `${STORAGE_KEY_PREFIX}${trimmed}`;
}

/**
 * Removes the legacy unscoped key so pre-existing shared metadata can never leak across accounts.
 */
export function clearLegacyRecentOrders() {
  try {
    window.localStorage.removeItem(LEGACY_STORAGE_KEY);
  } catch {
    // Ignore storage errors (private mode / quota exceeded).
  }
}

/**
 * Loads real order snapshots retrieved during this browser profile for the given authenticated user.
 * Returns an empty array when unauthenticated or when no userId is supplied.
 */
export function loadRecentOrders(userId) {
  const storageKey = getScopedStorageKey(userId);
  if (!storageKey) {
    return [];
  }
  try {
    const raw = window.localStorage.getItem(storageKey);
    if (!raw) {
      return [];
    }
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed)
      ? parsed.filter((item) => item && typeof item.orderId === 'string')
      : [];
  } catch {
    return [];
  }
}

/**
 * Persists a recent order snapshot strictly under the authenticated user's scoped key.
 * No-op when unauthenticated so order metadata is never written to a shared key.
 */
export function upsertRecentOrder(entry, userId) {
  const storageKey = getScopedStorageKey(userId);
  if (!storageKey || !entry || typeof entry.orderId !== 'string' || !entry.orderId.trim()) {
    return;
  }
  try {
    const current = loadRecentOrders(userId);
    const existing = current.find((item) => item.orderId === entry.orderId) || {};
    const merged = {
      ...existing,
      ...entry,
      orderId: entry.orderId.trim(),
      lastSeenAt: new Date().toISOString(),
    };
    const next = [merged, ...current.filter((item) => item.orderId !== merged.orderId)].slice(
      0,
      MAX_RECENT_ORDERS
    );
    window.localStorage.setItem(storageKey, JSON.stringify(next));
  } catch {
    // Ignore storage errors (private mode / quota exceeded).
  }
}

/**
 * Removes cached recent orders for the specified user only (and clears any legacy unscoped key),
 * preserving other accounts' scoped data.
 */
export function clearRecentOrders(userId) {
  clearLegacyRecentOrders();
  const storageKey = getScopedStorageKey(userId);
  if (!storageKey) {
    return;
  }
  try {
    window.localStorage.removeItem(storageKey);
  } catch {
    // Ignore storage errors.
  }
}

export function summarizeOrders(orders) {
  const activeStatuses = new Set(['PLACED', 'ACCEPTED', 'READY', 'PICKED_UP']);
  let active = 0;
  let pendingDispatch = 0;
  let delivered = 0;

  for (const order of orders) {
    if (activeStatuses.has(order.status)) {
      active += 1;
    }
    if (order.status === 'READY' && !order.assignedRiderId) {
      pendingDispatch += 1;
    }
    if (order.status === 'DELIVERED') {
      delivered += 1;
    }
  }

  return {
    total: orders.length,
    active,
    pendingDispatch,
    delivered,
  };
}
