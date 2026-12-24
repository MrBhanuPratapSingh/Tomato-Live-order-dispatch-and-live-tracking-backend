import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { ArrowRightIcon, ShieldIcon, TrackingIcon } from '../components/Icons.jsx';
import { OrderStatusBadge } from '../components/StatusBadge.jsx';
import { useAuth } from '../context/AuthContext.jsx';
import { loadRecentOrders } from '../utils/recentOrders.js';

export default function LiveTrackingHubPage() {
  const navigate = useNavigate();
  const { isAuthenticated, user } = useAuth();
  const [orderIdInput, setOrderIdInput] = useState('');
  const recentOrders = isAuthenticated ? loadRecentOrders(user?.userId) : [];

  const handleSubmit = (e) => {
    e.preventDefault();
    const trimmed = orderIdInput.trim();
    if (!trimmed) {
      return;
    }
    navigate(`/orders/${encodeURIComponent(trimmed)}/track`);
  };

  const restrictedRole = isAuthenticated && (user?.role === 'RESTAURANT' || user?.role === 'RIDER');

  return (
    <div className="space-y-6">
      <div className="space-y-1">
        <h1 className="text-2xl font-bold tracking-tight text-slate-900">Live Tracking</h1>
        <p className="text-sm text-slate-600">
          Open real-time order streams powered by authenticated Server-Sent Events (SSE),
          Haversine ETA estimation, and Leaflet OpenStreetMap visualization.
        </p>
      </div>

      {restrictedRole ? (
        <div className="flex items-start gap-3 rounded-2xl border border-amber-200 bg-amber-50 p-4 text-sm text-amber-800">
          <ShieldIcon className="mt-0.5 h-5 w-5 shrink-0 text-amber-600" />
          <div>
            <p className="font-semibold">Role restriction notice</p>
            <p className="mt-0.5 text-xs leading-relaxed text-amber-700">
              <code className="font-mono">GET /api/orders/&#123;id&#125;/track</code> is restricted
              to the owning <code className="font-semibold">CUSTOMER</code> and{' '}
              <code className="font-semibold">ADMIN</code> roles. Your current account ({user.role})
              will receive HTTP 403 if it attempts to open the SSE stream.
            </p>
          </div>
        </div>
      ) : null}

      <section className="rounded-2xl border border-red-100 bg-gradient-to-br from-white via-white to-red-50/60 p-6 shadow-xs">
        <div className="flex items-center gap-3">
          <span className="inline-flex h-10 w-10 items-center justify-center rounded-xl bg-red-600 text-white shadow-xs">
            <TrackingIcon className="h-5 w-5" />
          </span>
          <div>
            <h2 className="text-base font-bold text-slate-900">Launch Live Order Map</h2>
            <p className="text-xs text-slate-500">
              Uses <code className="font-mono">fetch()</code> + <code className="font-mono">ReadableStream</code> with Bearer JWT headers (never query tokens).
            </p>
          </div>
        </div>

        <form onSubmit={handleSubmit} className="mt-5 flex flex-col gap-3 sm:flex-row">
          <input
            type="text"
            value={orderIdInput}
            onChange={(e) => setOrderIdInput(e.target.value)}
            placeholder="550e8400-e29b-41d4-a716-446655440000"
            aria-label="Order ID"
            className="flex-1 rounded-xl border border-slate-300 bg-white px-4 py-2.5 font-mono text-sm text-slate-900 placeholder-slate-400 focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
          />
          <button
            type="submit"
            disabled={!orderIdInput.trim()}
            className="inline-flex items-center justify-center gap-2 rounded-xl bg-red-600 px-5 py-2.5 text-sm font-semibold text-white shadow-xs transition hover:bg-red-700 disabled:cursor-not-allowed disabled:opacity-50"
          >
            Open Live Map
            <ArrowRightIcon className="h-4 w-4" />
          </button>
        </form>
      </section>

      <section className="rounded-2xl border border-slate-200 bg-white shadow-xs">
        <div className="border-b border-slate-200 px-6 py-4">
          <h2 className="text-base font-bold text-slate-900">Recently Tracked Orders</h2>
          <p className="text-xs text-slate-500">
            Jump back into live streams for orders viewed in this session.
          </p>
        </div>

        {recentOrders.length === 0 ? (
          <div className="px-6 py-10 text-center text-xs text-slate-500">
            No orders tracked yet in this browser session. Enter an order UUID above to start.
          </div>
        ) : (
          <ul className="divide-y divide-slate-100">
            {recentOrders.map((order) => (
              <li
                key={order.orderId}
                className="flex flex-wrap items-center justify-between gap-3 px-6 py-3.5 transition hover:bg-slate-50/80"
              >
                <div className="flex flex-wrap items-center gap-3">
                  <OrderStatusBadge status={order.status} />
                  <span className="font-mono text-xs font-medium text-slate-800">
                    {order.orderId}
                  </span>
                </div>
                <Link
                  to={`/orders/${encodeURIComponent(order.orderId)}/track`}
                  className="inline-flex items-center gap-1.5 rounded-lg bg-red-600 px-3.5 py-1.5 text-xs font-semibold text-white transition hover:bg-red-700"
                >
                  Open Map
                  <ArrowRightIcon className="h-3.5 w-3.5" />
                </Link>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
}
