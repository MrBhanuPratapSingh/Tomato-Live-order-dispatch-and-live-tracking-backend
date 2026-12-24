import { useCallback, useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { API_BASE_URL, apiClient } from '../api/client.js';
import {
  ArrowRightIcon,
  CheckCircleIcon,
  ClockIcon,
  OrdersIcon,
  RefreshIcon,
  RidersIcon,
  TrackingIcon,
} from '../components/Icons.jsx';
import { OrderStatusBadge, PaymentStatusBadge } from '../components/StatusBadge.jsx';
import { useAuth } from '../context/AuthContext.jsx';
import { loadRecentOrders, summarizeOrders } from '../utils/recentOrders.js';

function formatRelativeTime(iso) {
  if (!iso) {
    return '—';
  }
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return '—';
  }
  return date.toLocaleString([], {
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  });
}

export default function HomePage() {
  const navigate = useNavigate();
  const { isAuthenticated, user } = useAuth();
  const [orderIdInput, setOrderIdInput] = useState('');
  const [health, setHealth] = useState(null);
  const [error, setError] = useState(null);
  const [loading, setLoading] = useState(true);
  const [latencyMs, setLatencyMs] = useState(null);
  const [recentOrders, setRecentOrders] = useState(() =>
    isAuthenticated ? loadRecentOrders(user?.userId) : []
  );
  const [riderOfferCount, setRiderOfferCount] = useState(null);

  const handleTrackSubmit = (e) => {
    e.preventDefault();
    const trimmed = orderIdInput.trim();
    if (!trimmed) {
      return;
    }
    navigate(`/orders/${encodeURIComponent(trimmed)}/track`);
  };

  const checkHealth = useCallback(async () => {
    setLoading(true);
    setError(null);
    const started = performance.now();
    try {
      const response = await apiClient.get('/api/health');
      setHealth(response.data);
      setLatencyMs(Math.round(performance.now() - started));
    } catch (err) {
      setHealth(null);
      setLatencyMs(null);
      setError(err.message || 'Unable to reach backend API');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    checkHealth();
  }, [checkHealth]);

  useEffect(() => {
    setRecentOrders(isAuthenticated ? loadRecentOrders(user?.userId) : []);
  }, [isAuthenticated, user?.userId]);

  useEffect(() => {
    if (!isAuthenticated || user?.role !== 'RIDER' || !user?.userId) {
      setRiderOfferCount(null);
      return;
    }
    let active = true;
    apiClient
      .get(`/api/riders/${encodeURIComponent(user.userId)}/offers`)
      .then((res) => {
        if (active && Array.isArray(res?.data?.offers)) {
          setRiderOfferCount(res.data.offers.length);
        }
      })
      .catch(() => {
        if (active) {
          setRiderOfferCount(null);
        }
      });
    return () => {
      active = false;
    };
  }, [isAuthenticated, user?.role, user?.userId]);

  const summary = summarizeOrders(recentOrders);
  const hasSessionOrders = summary.total > 0;
  const pendingDispatchValue =
    user?.role === 'RIDER' && riderOfferCount !== null
      ? riderOfferCount
      : hasSessionOrders
        ? summary.pendingDispatch
        : '—';
  const pendingDispatchNote =
    user?.role === 'RIDER' && riderOfferCount !== null
      ? 'Live pending offers assigned to you'
      : hasSessionOrders
        ? 'READY session orders without rider'
        : 'No aggregate dispatch API';

  const kpiCards = [
    {
      label: 'Active Orders',
      value: hasSessionOrders ? summary.active : '—',
      subtitle: hasSessionOrders
        ? 'From verified orders viewed this session'
        : 'Open an order to populate session metrics',
      icon: OrdersIcon,
      accent: 'bg-sky-50 text-sky-600 border-sky-100',
    },
    {
      label: 'Available Riders',
      value: '—',
      subtitle: 'No fleet-wide rider list API exposed',
      icon: RidersIcon,
      accent: 'bg-slate-100 text-slate-600 border-slate-200',
      action:
        user?.role === 'RIDER' || user?.role === 'ADMIN' || !isAuthenticated
          ? { label: 'Open Riders', to: '/riders' }
          : null,
    },
    {
      label: 'Pending Dispatches',
      value: pendingDispatchValue,
      subtitle: pendingDispatchNote,
      icon: ClockIcon,
      accent: 'bg-amber-50 text-amber-600 border-amber-100',
    },
    {
      label: 'Delivered Orders',
      value: hasSessionOrders ? summary.delivered : '—',
      subtitle: hasSessionOrders
        ? 'From verified orders viewed this session'
        : 'No aggregate order count API exposed',
      icon: CheckCircleIcon,
      accent: 'bg-emerald-50 text-emerald-600 border-emerald-100',
    },
  ];

  return (
    <div className="space-y-6">
      {/* Page Header */}
      <section className="flex flex-wrap items-end justify-between gap-4">
        <div className="space-y-1.5">
          <div className="inline-flex items-center gap-2 rounded-full border border-slate-200 bg-white px-3 py-1 text-xs font-medium text-slate-600 shadow-xs">
            <span
              className={`h-2 w-2 rounded-full ${
                loading
                  ? 'bg-slate-300 animate-pulse'
                  : health
                    ? 'bg-emerald-500'
                    : 'bg-amber-500'
              }`}
            />
            {loading
              ? 'Checking backend connectivity...'
              : health
                ? `System Online · ${health.status}${latencyMs != null ? ` (${latencyMs} ms)` : ''}`
                : 'Backend Offline / Unreachable'}
          </div>
          <h1 className="text-2xl font-bold tracking-tight text-slate-900 sm:text-3xl">
            Order Dispatch &amp; Live Tracking
          </h1>
          <p className="max-w-2xl text-sm text-slate-600">
            Operational overview for JWT-authenticated order workflows, Redis GEO rider dispatch,
            verified payment webhooks, and real-time Server-Sent Events (SSE) tracking with ETA.
          </p>
        </div>

        <div className="flex items-center gap-2.5">
          <Link
            to="/orders"
            className="inline-flex items-center gap-1.5 rounded-xl border border-slate-200 bg-white px-4 py-2 text-xs font-semibold text-slate-700 shadow-xs transition hover:border-slate-300 hover:bg-slate-50"
          >
            Manage Orders
          </Link>
          <Link
            to="/tracking"
            className="inline-flex items-center gap-1.5 rounded-xl bg-red-600 px-4 py-2 text-xs font-semibold text-white shadow-xs transition hover:bg-red-700"
          >
            <TrackingIcon className="h-4 w-4" />
            Live Tracking
          </Link>
        </div>
      </section>

      {/* KPI Cards (real data only — no fabricated metrics) */}
      <section className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4" aria-label="Operational metrics">
        {kpiCards.map(({ label, value, subtitle, icon: Icon, accent, action }) => (
          <div
            key={label}
            className="flex flex-col justify-between rounded-2xl border border-slate-200 bg-white p-5 shadow-xs transition hover:border-slate-300"
          >
            <div className="flex items-start justify-between gap-3">
              <div>
                <p className="text-xs font-semibold uppercase tracking-wide text-slate-500">
                  {label}
                </p>
                <p className="mt-2 text-3xl font-bold tracking-tight text-slate-900">{value}</p>
              </div>
              <span
                className={`inline-flex h-10 w-10 shrink-0 items-center justify-center rounded-xl border ${accent}`}
              >
                <Icon className="h-5 w-5" />
              </span>
            </div>
            <div className="mt-4 flex items-center justify-between gap-2 border-t border-slate-100 pt-3">
              <p className="text-xs text-slate-500">{subtitle}</p>
              {action ? (
                <Link
                  to={action.to}
                  className="shrink-0 text-xs font-semibold text-red-600 hover:text-red-700"
                >
                  {action.label}
                </Link>
              ) : null}
            </div>
          </div>
        ))}
      </section>

      {/* Prominent Live Tracking Quick Launch */}
      <section className="rounded-2xl border border-red-100 bg-gradient-to-br from-white via-white to-red-50/60 p-6 shadow-xs">
        <div className="flex flex-col gap-5 lg:flex-row lg:items-center lg:justify-between">
          <div className="space-y-1.5">
            <div className="inline-flex items-center gap-1.5 rounded-full border border-red-200 bg-red-50 px-2.5 py-0.5 text-[11px] font-semibold text-red-700">
              <span className="h-1.5 w-1.5 rounded-full bg-red-600" />
              Real-Time SSE + Leaflet Map
            </div>
            <h2 className="text-lg font-bold text-slate-900">Track an Order Live</h2>
            <p className="max-w-xl text-sm text-slate-600">
              Enter an order UUID to connect directly to{' '}
              <code className="rounded bg-slate-100 px-1.5 py-0.5 font-mono text-xs text-slate-700">
                GET /api/orders/&#123;id&#125;/track
              </code>{' '}
              for live GPS coordinates, ETA phases, and automatic reconnection.
            </p>
          </div>

          <form onSubmit={handleTrackSubmit} className="flex w-full max-w-lg flex-col gap-2.5 sm:flex-row">
            <input
              type="text"
              value={orderIdInput}
              onChange={(e) => setOrderIdInput(e.target.value)}
              placeholder="550e8400-e29b-41d4-a716-446655440000"
              aria-label="Order ID"
              className="flex-1 rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 font-mono text-sm text-slate-900 placeholder-slate-400 shadow-xs transition focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
            />
            <button
              type="submit"
              disabled={!orderIdInput.trim()}
              className="inline-flex items-center justify-center gap-2 rounded-xl bg-red-600 px-5 py-2.5 text-sm font-semibold text-white shadow-xs transition hover:bg-red-700 disabled:cursor-not-allowed disabled:opacity-50"
            >
              Track Order
              <ArrowRightIcon className="h-4 w-4" />
            </button>
          </form>
        </div>
      </section>

      {/* Main Grid: Recent Orders + System Health */}
      <section className="grid gap-6 xl:grid-cols-3">
        <div className="rounded-2xl border border-slate-200 bg-white shadow-xs xl:col-span-2">
          <div className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-200 px-6 py-4">
            <div>
              <h2 className="text-base font-bold text-slate-900">Recent Orders</h2>
              <p className="text-xs text-slate-500">
                Real orders fetched or tracked in this browser session (no aggregate list API on backend).
              </p>
            </div>
            <Link
              to="/orders"
              className="inline-flex items-center gap-1 text-xs font-semibold text-red-600 hover:text-red-700"
            >
              Lookup order
              <ArrowRightIcon className="h-3.5 w-3.5" />
            </Link>
          </div>

          {recentOrders.length === 0 ? (
            <div className="px-6 py-12 text-center">
              <div className="mx-auto inline-flex h-11 w-11 items-center justify-center rounded-xl border border-slate-200 bg-slate-50 text-slate-400">
                <OrdersIcon className="h-5 w-5" />
              </div>
              <h3 className="mt-3 text-sm font-semibold text-slate-900">
                No orders inspected yet
              </h3>
              <p className="mx-auto mt-1 max-w-sm text-xs leading-relaxed text-slate-500">
                The backend does not expose a global orders list endpoint. Look up or track any
                authorized order UUID and it will appear here automatically.
              </p>
              <div className="mt-5 flex items-center justify-center gap-3">
                <Link
                  to="/orders"
                  className="rounded-lg bg-red-600 px-4 py-2 text-xs font-semibold text-white shadow-xs transition hover:bg-red-700"
                >
                  Open Orders
                </Link>
              </div>
            </div>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full text-left text-sm">
                <thead className="border-b border-slate-200 bg-slate-50/80 text-[11px] font-semibold uppercase tracking-wide text-slate-500">
                  <tr>
                    <th className="px-6 py-3">Order ID</th>
                    <th className="px-4 py-3">Status</th>
                    <th className="px-4 py-3">Payment</th>
                    <th className="px-4 py-3">Updated</th>
                    <th className="px-6 py-3 text-right">Action</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-100">
                  {recentOrders.slice(0, 8).map((order) => (
                    <tr key={order.orderId} className="transition hover:bg-slate-50/80">
                      <td className="px-6 py-3.5 font-mono text-xs font-medium text-slate-900">
                        <span className="block max-w-[190px] truncate" title={order.orderId}>
                          {order.orderId}
                        </span>
                      </td>
                      <td className="px-4 py-3.5">
                        <OrderStatusBadge status={order.status} />
                      </td>
                      <td className="px-4 py-3.5">
                        {order.paymentStatus ? (
                          <PaymentStatusBadge status={order.paymentStatus} />
                        ) : (
                          <span className="text-xs text-slate-400">—</span>
                        )}
                      </td>
                      <td className="px-4 py-3.5 text-xs text-slate-500">
                        {formatRelativeTime(order.updatedAt || order.lastSeenAt)}
                      </td>
                      <td className="px-6 py-3.5 text-right">
                        <Link
                          to={`/orders/${encodeURIComponent(order.orderId)}/track`}
                          className="inline-flex items-center gap-1 rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs font-semibold text-slate-700 transition hover:border-red-200 hover:bg-red-50 hover:text-red-700"
                        >
                          Track
                        </Link>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>

        {/* Backend Health Panel */}
        <div className="flex flex-col rounded-2xl border border-slate-200 bg-white p-6 shadow-xs">
          <div className="flex items-start justify-between gap-3">
            <div>
              <h2 className="text-base font-bold text-slate-900">System Health</h2>
              <p className="mt-0.5 text-xs text-slate-500">
                <code className="font-mono text-[11px] text-slate-600">
                  GET {API_BASE_URL}/api/health
                </code>
              </p>
            </div>
            <button
              type="button"
              onClick={checkHealth}
              disabled={loading}
              className="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs font-semibold text-slate-700 transition hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-60"
            >
              <RefreshIcon className={`h-3.5 w-3.5 ${loading ? 'animate-spin' : ''}`} />
              {loading ? 'Checking' : 'Recheck'}
            </button>
          </div>

          <div className="mt-5 flex-1">
            {loading ? (
              <div className="space-y-2.5">
                <div className="h-8 w-36 animate-pulse rounded-full bg-slate-100" />
                <div className="h-24 animate-pulse rounded-xl bg-slate-100" />
              </div>
            ) : health ? (
              <div className="space-y-4">
                <div className="inline-flex items-center gap-2 rounded-full border border-emerald-200 bg-emerald-50 px-3 py-1 text-xs font-semibold text-emerald-700">
                  <span className="h-2 w-2 rounded-full bg-emerald-500" />
                  Connected ({health.status})
                </div>
                <pre className="overflow-x-auto rounded-xl border border-slate-200 bg-slate-50 p-3.5 font-mono text-[11px] text-slate-700">
                  {JSON.stringify(health, null, 2)}
                </pre>
              </div>
            ) : (
              <div className="space-y-3">
                <div className="inline-flex items-center gap-2 rounded-full border border-amber-200 bg-amber-50 px-3 py-1 text-xs font-semibold text-amber-800">
                  <span className="h-2 w-2 rounded-full bg-amber-500" />
                  Backend Offline / Unreachable
                </div>
                <p className="text-xs leading-relaxed text-slate-600">{error}</p>
              </div>
            )}
          </div>

          <div className="mt-5 border-t border-slate-100 pt-4 text-xs text-slate-500">
            API documentation:{' '}
            <a
              href={`${API_BASE_URL}/docs`}
              target="_blank"
              rel="noreferrer"
              className="font-semibold text-red-600 underline underline-offset-4 hover:text-red-700"
            >
              {API_BASE_URL}/docs
            </a>
          </div>
        </div>
      </section>
    </div>
  );
}
