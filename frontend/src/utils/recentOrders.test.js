import { beforeEach, describe, expect, it } from 'vitest';
import {
  clearLegacyRecentOrders,
  clearRecentOrders,
  loadRecentOrders,
  upsertRecentOrder,
} from './recentOrders.js';

describe('recentOrders per-user storage isolation', () => {
  beforeEach(() => {
    window.localStorage.clear();
  });

  it('returns empty and refuses to persist when userId is missing (logged out)', () => {
    upsertRecentOrder({ orderId: 'ord-unauth', status: 'PLACED' }, null);
    upsertRecentOrder({ orderId: 'ord-unauth-2', status: 'PLACED' }, undefined);
    upsertRecentOrder({ orderId: 'ord-unauth-3', status: 'PLACED' }, '   ');

    expect(loadRecentOrders(null)).toEqual([]);
    expect(loadRecentOrders(undefined)).toEqual([]);
    expect(window.localStorage.length).toBe(0);
  });

  it('isolates recent orders between accounts without losing legitimate data', () => {
    upsertRecentOrder({ orderId: 'ord-a-1', status: 'PLACED', customerId: 'user-a' }, 'user-a');
    upsertRecentOrder({ orderId: 'ord-b-1', status: 'READY', customerId: 'user-b' }, 'user-b');

    expect(loadRecentOrders('user-a').map((o) => o.orderId)).toEqual(['ord-a-1']);
    expect(loadRecentOrders('user-b').map((o) => o.orderId)).toEqual(['ord-b-1']);
    // Signed-out view sees neither user's data.
    expect(loadRecentOrders(null)).toEqual([]);
  });

  it('clears only the specified user data and removes legacy unscoped key', () => {
    window.localStorage.setItem(
      'tomato_live_recent_orders',
      JSON.stringify([{ orderId: 'ord-legacy', status: 'PLACED' }])
    );
    upsertRecentOrder({ orderId: 'ord-a-1', status: 'PLACED' }, 'user-a');
    upsertRecentOrder({ orderId: 'ord-b-1', status: 'READY' }, 'user-b');

    // Legacy key is never loaded for any user.
    expect(loadRecentOrders('user-a').map((o) => o.orderId)).toEqual(['ord-a-1']);

    clearRecentOrders('user-a');
    expect(window.localStorage.getItem('tomato_live_recent_orders')).toBeNull();
    expect(loadRecentOrders('user-a')).toEqual([]);
    // User B's legitimate data remains untouched.
    expect(loadRecentOrders('user-b').map((o) => o.orderId)).toEqual(['ord-b-1']);
  });

  it('removes legacy unscoped metadata cleanly via clearLegacyRecentOrders', () => {
    window.localStorage.setItem(
      'tomato_live_recent_orders',
      JSON.stringify([{ orderId: 'ord-legacy', status: 'DELIVERED' }])
    );
    upsertRecentOrder({ orderId: 'ord-b-1', status: 'READY' }, 'user-b');

    clearLegacyRecentOrders();

    expect(window.localStorage.getItem('tomato_live_recent_orders')).toBeNull();
    expect(loadRecentOrders('user-b').map((o) => o.orderId)).toEqual(['ord-b-1']);
  });
});
