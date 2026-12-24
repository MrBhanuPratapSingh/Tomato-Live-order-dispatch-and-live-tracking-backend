import { useEffect } from 'react';
import { Link, useParams } from 'react-router-dom';
import { AlertIcon } from '../components/Icons.jsx';
import LoginForm from '../components/LoginForm.jsx';
import OrderTrackingMap from '../components/OrderTrackingMap.jsx';
import { OrderStatusBadge } from '../components/StatusBadge.jsx';
import { useAuth } from '../context/AuthContext.jsx';
import { useOrderTracking } from '../hooks/useOrderTracking.js';
import { upsertRecentOrder } from '../utils/recentOrders.js';

const ORDER_STEPS = [
  { key: 'PLACED', label: 'Placed' },
  { key: 'ACCEPTED', label: 'Accepted' },
  { key: 'READY', label: 'Ready' },
  { key: 'PICKED_UP', label: 'Picked up' },
  { key: 'DELIVERED', label: 'Delivered' },
];

const CONNECTION_BADGES = {
  idle: {
    label: 'Idle',
    classes: 'border-slate-200 bg-slate-100 text-slate-700',
    dot: 'bg-slate-400',
  },
  connecting: {
    label: 'Connecting...',
    classes: 'border-sky-200 bg-sky-50 text-sky-700',
    dot: 'bg-sky-500 animate-pulse',
  },
  live: {
    label: 'Live',
    classes: 'border-emerald-200 bg-emerald-50 text-emerald-700',
    dot: 'bg-emerald-500 animate-pulse',
  },
  reconnecting: {
    label: 'Reconnecting...',
    classes: 'border-amber-200 bg-amber-50 text-amber-800',
    dot: 'bg-amber-500 animate-pulse',
  },
  offline: {
    label: 'Offline',
    classes: 'border-amber-200 bg-amber-50 text-amber-800',
    dot: 'bg-amber-500',
  },
  completed: {
    label: 'Completed',
    classes: 'border-emerald-200 bg-emerald-50 text-emerald-700',
    dot: 'bg-emerald-500',
  },
  error: {
    label: 'Error',
    classes: 'border-red-200 bg-red-50 text-red-700',
    dot: 'bg-red-500',
  },
};

function describeEta(snapshot) {
  const eta = snapshot?.eta;
  const phase = eta?.etaPhase;
  const minutes = eta?.etaMinutes;
  const distanceKm = eta?.distanceKm;

  if (phase === 'PREPARING') {
    return {
      headline: 'Preparing your order',
      detail: 'The restaurant is preparing your food. ETA will appear once a rider is assigned.',
      metric: null,
    };
  }
  if (phase === 'AWAITING_RIDER') {
    return {
      headline: 'Finding a rider',
      detail: 'Your order is ready. Assigning the nearest available rider now.',
      metric: null,
    };
  }
  if (phase === 'RIDER_OFFLINE') {
    return {
      headline: 'Rider offline',
      detail:
        'Waiting for a fresh GPS update from your assigned rider. No stale location is shown.',
      metric: null,
    };
  }
  if (phase === 'COMPLETED') {
    return {
      headline: 'Order delivered',
      detail: 'Enjoy your meal! Live tracking has ended.',
      metric: '0 min',
    };
  }
  if (phase === 'CANCELLED') {
    return {
      headline: 'Order cancelled',
      detail: 'This order was cancelled. Live tracking has ended.',
      metric: null,
    };
  }
  if (phase === 'TO_PICKUP') {
    return {
      headline: 'Rider heading to restaurant',
      detail:
        minutes != null
          ? `Estimated total delivery time${distanceKm != null ? ` (${distanceKm.toFixed(2)} km road est.)` : ''}.`
          : 'Waiting for required pickup coordinates to calculate ETA.',
      metric: minutes != null ? `${minutes} min` : null,
    };
  }
  if (phase === 'TO_DESTINATION') {
    return {
      headline: minutes === 0 ? 'Rider is arriving now' : 'Rider on the way to you',
      detail:
        distanceKm != null
          ? `Approx. ${distanceKm.toFixed(2)} km remaining (estimate).`
          : 'Live estimate updates as your rider moves.',
      metric: minutes === 0 ? 'Arriving' : minutes != null ? `${minutes} min` : null,
    };
  }

  return {
    headline: 'Status unavailable',
    detail: 'Waiting for tracking data.',
    metric: null,
  };
}

function formatTimestamp(isoString) {
  if (!isoString) {
    return '—';
  }
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) {
    return '—';
  }
  return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

function formatCoords(point) {
  if (!point || typeof point.latitude !== 'number' || typeof point.longitude !== 'number') {
    return 'Unavailable';
  }
  return `${point.latitude.toFixed(5)}, ${point.longitude.toFixed(5)}`;
}

export default function OrderTrackingPage() {
  const { orderId } = useParams();
  const { accessToken, isAuthenticated, user, handleAuthExpired } = useAuth();
  const activeUserId = isAuthenticated ? user?.userId : null;
  const { snapshot, connectionState, error, reconnect } = useOrderTracking(
    orderId,
    isAuthenticated ? accessToken : null,
    { onUnauthorized: handleAuthExpired }
  );

  useEffect(() => {
    if (activeUserId && (snapshot?.orderId || (orderId && snapshot?.status))) {
      upsertRecentOrder(
        {
          orderId: snapshot.orderId || orderId,
          status: snapshot.status,
          assignedRiderId: snapshot.assignedRiderId || null,
          updatedAt: snapshot.updatedAt || null,
        },
        activeUserId
      );
    }
  }, [
    activeUserId,
    orderId,
    snapshot?.orderId,
    snapshot?.status,
    snapshot?.assignedRiderId,
    snapshot?.updatedAt,
  ]);

  if (!isAuthenticated) {
    return (
      <div className="space-y-6 py-4">
        <div className="text-center">
          <Link to="/" className="text-xs font-semibold text-red-600 hover:text-red-700">
            &larr; Back to Dashboard
          </Link>
        </div>
        <LoginForm heading="Sign in to track your order" />
      </div>
    );
  }

  const badge = CONNECTION_BADGES[connectionState] || CONNECTION_BADGES.idle;
  const currentStatus = snapshot?.status || null;
  const isCancelled = currentStatus === 'CANCELLED';
  const isDelivered = currentStatus === 'DELIVERED';
  const activeStepIndex = ORDER_STEPS.findIndex((step) => step.key === currentStatus);
  const etaDisplay = describeEta(snapshot);
  const hasAssignedRider = Boolean(snapshot?.assignedRiderId);
  const riderOnline = Boolean(snapshot?.riderOnline);

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="space-y-1">
          <Link to="/tracking" className="text-xs font-semibold text-red-600 hover:text-red-700">
            &larr; Back to Live Tracking
          </Link>
          <h1 className="text-2xl font-bold tracking-tight text-slate-900 sm:text-3xl">
            Live Order Tracking
          </h1>
          <p className="break-all font-mono text-xs text-slate-500">Order ID: {orderId}</p>
        </div>

        <div className="flex items-center gap-3">
          <span
            data-testid="connection-badge"
            className={`inline-flex items-center gap-2 rounded-full border px-3 py-1 text-xs font-semibold ${badge.classes}`}
          >
            <span className={`h-2 w-2 rounded-full ${badge.dot}`} />
            {badge.label}
          </span>
          {(connectionState === 'offline' || connectionState === 'error') &&
          !isDelivered &&
          !isCancelled ? (
            <button
              type="button"
              onClick={reconnect}
              className="rounded-lg bg-red-600 px-3.5 py-1.5 text-xs font-semibold text-white shadow-xs transition hover:bg-red-700"
            >
              Retry
            </button>
          ) : null}
        </div>
      </div>

      {connectionState === 'reconnecting' ? (
        <div className="flex items-center gap-2.5 rounded-xl border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-800">
          <AlertIcon className="h-4 w-4 shrink-0 text-amber-600" />
          <span>Connection interrupted. Attempting to reconnect automatically...</span>
        </div>
      ) : null}

      {error ? (
        <div
          role="alert"
          className="flex items-start gap-2.5 rounded-xl border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-800"
        >
          <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
          <div>
            <p className="font-semibold">
              {error.status ? `Error ${error.status}` : 'Tracking error'}
            </p>
            <p className="mt-0.5 text-red-700">{error.message}</p>
          </div>
        </div>
      ) : null}

      {!snapshot && (connectionState === 'connecting' || connectionState === 'reconnecting') ? (
        <div className="rounded-2xl border border-slate-200 bg-white p-10 text-center shadow-xs">
          <div className="mx-auto h-7 w-7 animate-spin rounded-full border-2 border-slate-200 border-t-red-600" />
          <p className="mt-3 text-sm font-medium text-slate-600">
            Connecting to live order stream...
          </p>
        </div>
      ) : null}

      {snapshot ? (
        <>
          <section
            className={`rounded-2xl border p-6 shadow-xs ${
              isCancelled
                ? 'border-rose-200 bg-rose-50/60'
                : isDelivered
                  ? 'border-emerald-200 bg-emerald-50/60'
                  : 'border-slate-200 bg-white'
            }`}
          >
            <div className="flex flex-wrap items-center justify-between gap-4">
              <div className="space-y-1.5">
                <div className="flex flex-wrap items-center gap-2">
                  <OrderStatusBadge status={snapshot.status} />
                  {snapshot.eta?.etaPhase ? (
                    <span className="text-[11px] font-semibold uppercase tracking-wider text-slate-500">
                      {snapshot.eta.etaPhase}
                    </span>
                  ) : null}
                </div>
                <h2 className="text-xl font-bold text-slate-900">{etaDisplay.headline}</h2>
                <p className="text-sm text-slate-600">{etaDisplay.detail}</p>
              </div>
              {etaDisplay.metric ? (
                <div className="rounded-2xl border border-slate-200 bg-slate-50 px-6 py-3.5 text-center shadow-xs">
                  <div className="text-2xl font-bold tracking-tight text-slate-900">
                    {etaDisplay.metric}
                  </div>
                  <div className="text-[11px] font-semibold uppercase tracking-wider text-slate-500">
                    ETA
                  </div>
                </div>
              ) : null}
            </div>

            {!isCancelled ? (
              <ol className="mt-6 grid grid-cols-5 gap-2 sm:gap-3" aria-label="Order progress">
                {ORDER_STEPS.map((step, index) => {
                  const completed = activeStepIndex >= 0 && index <= activeStepIndex;
                  const current = index === activeStepIndex;
                  return (
                    <li key={step.key} className="space-y-2 text-center">
                      <div
                        className={`h-2 rounded-full transition-colors ${
                          completed
                            ? isDelivered
                              ? 'bg-emerald-500'
                              : 'bg-red-600'
                            : 'bg-slate-200'
                        }`}
                      />
                      <span
                        className={`block text-[11px] sm:text-xs ${
                          current
                            ? 'font-semibold text-slate-900'
                            : completed
                              ? 'font-medium text-slate-600'
                              : 'text-slate-400'
                        }`}
                      >
                        {step.label}
                      </span>
                    </li>
                  );
                })}
              </ol>
            ) : null}
          </section>

          <section className="grid grid-cols-1 gap-6 lg:grid-cols-3">
            <div className="lg:col-span-2">
              <OrderTrackingMap
                restaurantLocation={snapshot.restaurantLocation}
                deliveryLocation={snapshot.deliveryLocation}
                riderLocation={snapshot.riderLocation}
                riderOnline={snapshot.riderOnline}
              />
            </div>

            <aside className="space-y-4">
              <div className="space-y-3 rounded-2xl border border-slate-200 bg-white p-5 shadow-xs">
                <div className="flex items-center justify-between gap-2">
                  <h3 className="text-sm font-bold text-slate-900">Rider Status</h3>
                  {hasAssignedRider ? (
                    <span
                      className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-semibold ${
                        riderOnline
                          ? 'border-emerald-200 bg-emerald-50 text-emerald-700'
                          : 'border-amber-200 bg-amber-50 text-amber-800'
                      }`}
                    >
                      <span
                        className={`h-1.5 w-1.5 rounded-full ${
                          riderOnline ? 'bg-emerald-500' : 'bg-amber-500'
                        }`}
                      />
                      {riderOnline ? 'Online' : 'Offline'}
                    </span>
                  ) : (
                    <span className="text-xs font-medium text-slate-400">Not assigned</span>
                  )}
                </div>

                <dl className="divide-y divide-slate-100 text-xs">
                  <div className="flex items-center justify-between gap-2 py-2">
                    <dt className="text-slate-500">Rider ID</dt>
                    <dd className="max-w-[170px] truncate font-mono font-medium text-slate-800">
                      {snapshot.assignedRiderId || '—'}
                    </dd>
                  </div>
                  <div className="flex items-center justify-between gap-2 py-2">
                    <dt className="text-slate-500">Live position</dt>
                    <dd className="font-mono font-medium text-slate-800">
                      {riderOnline && snapshot.riderLocation
                        ? formatCoords(snapshot.riderLocation)
                        : 'Unavailable'}
                    </dd>
                  </div>
                  <div className="flex items-center justify-between gap-2 py-2">
                    <dt className="text-slate-500">Last GPS ping</dt>
                    <dd className="font-medium text-slate-800">
                      {riderOnline ? formatTimestamp(snapshot.riderLocation?.lastUpdatedAt) : '—'}
                    </dd>
                  </div>
                </dl>
              </div>

              <div className="space-y-3 rounded-2xl border border-slate-200 bg-white p-5 shadow-xs">
                <h3 className="text-sm font-bold text-slate-900">Locations &amp; Sync</h3>
                <dl className="divide-y divide-slate-100 text-xs">
                  <div className="flex items-center justify-between gap-2 py-2">
                    <dt className="text-slate-500">Restaurant</dt>
                    <dd className="font-mono font-medium text-slate-800">
                      {formatCoords(snapshot.restaurantLocation)}
                    </dd>
                  </div>
                  <div className="flex items-center justify-between gap-2 py-2">
                    <dt className="text-slate-500">Destination</dt>
                    <dd className="font-mono font-medium text-slate-800">
                      {formatCoords(snapshot.deliveryLocation)}
                    </dd>
                  </div>
                  <div className="flex items-center justify-between gap-2 py-2">
                    <dt className="text-slate-500">Updated</dt>
                    <dd className="font-medium text-slate-800">
                      {formatTimestamp(snapshot.updatedAt)}
                    </dd>
                  </div>
                </dl>
              </div>

              <Link
                to="/support"
                className="block rounded-xl border border-slate-200 bg-slate-50 px-4 py-3 text-center text-xs font-semibold text-slate-700 transition hover:border-red-200 hover:bg-red-50 hover:text-red-700"
              >
                Need help with this order? Open Support &rarr;
              </Link>
            </aside>
          </section>
        </>
      ) : null}
    </div>
  );
}
