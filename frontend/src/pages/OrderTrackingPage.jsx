import { Link, useParams } from 'react-router-dom';
import LoginForm from '../components/LoginForm.jsx';
import OrderTrackingMap from '../components/OrderTrackingMap.jsx';
import { useAuth } from '../context/AuthContext.jsx';
import { useOrderTracking } from '../hooks/useOrderTracking.js';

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
    classes: 'border-slate-700 bg-slate-800/80 text-slate-300',
    dot: 'bg-slate-400',
  },
  connecting: {
    label: 'Connecting...',
    classes: 'border-sky-700/60 bg-sky-950/60 text-sky-300',
    dot: 'bg-sky-400 animate-pulse',
  },
  live: {
    label: 'Live',
    classes: 'border-emerald-700/60 bg-emerald-950/60 text-emerald-300',
    dot: 'bg-emerald-400 animate-pulse',
  },
  reconnecting: {
    label: 'Reconnecting...',
    classes: 'border-amber-700/60 bg-amber-950/60 text-amber-300',
    dot: 'bg-amber-400 animate-pulse',
  },
  offline: {
    label: 'Offline',
    classes: 'border-amber-700/60 bg-amber-950/60 text-amber-300',
    dot: 'bg-amber-500',
  },
  completed: {
    label: 'Completed',
    classes: 'border-emerald-700/60 bg-emerald-950/60 text-emerald-300',
    dot: 'bg-emerald-400',
  },
  error: {
    label: 'Error',
    classes: 'border-rose-700/60 bg-rose-950/60 text-rose-300',
    dot: 'bg-rose-400',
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
      detail: 'Waiting for a fresh GPS update from your assigned rider. No stale location is shown.',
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
  const { accessToken, isAuthenticated, handleAuthExpired } = useAuth();
  const { snapshot, connectionState, error, reconnect } = useOrderTracking(
    orderId,
    isAuthenticated ? accessToken : null,
    { onUnauthorized: handleAuthExpired }
  );

  if (!isAuthenticated) {
    return (
      <div className="space-y-6">
        <div className="text-center">
          <Link to="/" className="text-xs font-medium text-rose-400 hover:text-rose-300">
            &larr; Back to Home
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
          <Link to="/" className="text-xs font-medium text-rose-400 hover:text-rose-300">
            &larr; Back to Home
          </Link>
          <h1 className="text-2xl font-bold tracking-tight text-white sm:text-3xl">
            Live Order Tracking
          </h1>
          <p className="font-mono text-xs text-slate-400 break-all">Order ID: {orderId}</p>
        </div>

        <div className="flex items-center gap-3">
          <span
            data-testid="connection-badge"
            className={`inline-flex items-center gap-2 rounded-full border px-3 py-1 text-xs font-medium ${badge.classes}`}
          >
            <span className={`h-2 w-2 rounded-full ${badge.dot}`} />
            {badge.label}
          </span>
          {(connectionState === 'offline' || connectionState === 'error') && !isDelivered && !isCancelled ? (
            <button
              type="button"
              onClick={reconnect}
              className="rounded-lg bg-rose-600 px-3 py-1.5 text-xs font-medium text-white transition hover:bg-rose-500"
            >
              Retry
            </button>
          ) : null}
        </div>
      </div>

      {connectionState === 'reconnecting' ? (
        <div className="rounded-xl border border-amber-700/60 bg-amber-950/50 px-4 py-3 text-sm text-amber-200">
          Connection interrupted. Attempting to reconnect automatically...
        </div>
      ) : null}

      {error ? (
        <div
          role="alert"
          className="rounded-xl border border-rose-700/60 bg-rose-950/60 px-4 py-3 text-sm text-rose-200"
        >
          <p className="font-medium">
            {error.status ? `Error ${error.status}` : 'Tracking error'}
          </p>
          <p className="mt-0.5 text-rose-300">{error.message}</p>
        </div>
      ) : null}

      {!snapshot && (connectionState === 'connecting' || connectionState === 'reconnecting') ? (
        <div className="rounded-2xl border border-slate-800 bg-slate-900/60 p-8 text-center">
          <div className="mx-auto h-6 w-6 animate-spin rounded-full border-2 border-slate-600 border-t-rose-500" />
          <p className="mt-3 text-sm text-slate-300">Connecting to live order stream...</p>
        </div>
      ) : null}

      {snapshot ? (
        <>
          <section
            className={`rounded-2xl border p-6 ${
              isCancelled
                ? 'border-rose-800/70 bg-rose-950/30'
                : isDelivered
                  ? 'border-emerald-800/70 bg-emerald-950/30'
                  : 'border-slate-800 bg-slate-900/70'
            }`}
          >
            <div className="flex flex-wrap items-center justify-between gap-4">
              <div className="space-y-1">
                <p className="text-xs font-semibold uppercase tracking-wider text-slate-400">
                  {snapshot.status}
                  {snapshot.eta?.etaPhase ? ` · ${snapshot.eta.etaPhase}` : ''}
                </p>
                <h2 className="text-xl font-semibold text-white">{etaDisplay.headline}</h2>
                <p className="text-sm text-slate-300">{etaDisplay.detail}</p>
              </div>
              {etaDisplay.metric ? (
                <div className="rounded-xl border border-slate-700/80 bg-slate-950/70 px-5 py-3 text-center">
                  <div className="text-2xl font-bold text-white">{etaDisplay.metric}</div>
                  <div className="text-[11px] uppercase tracking-wide text-slate-400">ETA</div>
                </div>
              ) : null}
            </div>

            {!isCancelled ? (
              <ol className="mt-6 grid grid-cols-5 gap-2" aria-label="Order progress">
                {ORDER_STEPS.map((step, index) => {
                  const completed = activeStepIndex >= 0 && index <= activeStepIndex;
                  const current = index === activeStepIndex;
                  return (
                    <li key={step.key} className="space-y-1.5 text-center">
                      <div
                        className={`h-2 rounded-full transition-colors ${
                          completed ? 'bg-rose-500' : 'bg-slate-800'
                        }`}
                      />
                      <span
                        className={`block text-[11px] sm:text-xs ${
                          current
                            ? 'font-semibold text-white'
                            : completed
                              ? 'text-slate-300'
                              : 'text-slate-500'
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
              <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5 space-y-3">
                <div className="flex items-center justify-between">
                  <h3 className="text-sm font-semibold text-white">Rider Status</h3>
                  {hasAssignedRider ? (
                    <span
                      className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 text-xs font-medium ${
                        riderOnline
                          ? 'bg-emerald-950 text-emerald-300 border border-emerald-700/60'
                          : 'bg-amber-950 text-amber-300 border border-amber-700/60'
                      }`}
                    >
                      <span
                        className={`h-1.5 w-1.5 rounded-full ${
                          riderOnline ? 'bg-emerald-400' : 'bg-amber-400'
                        }`}
                      />
                      {riderOnline ? 'Online' : 'Offline'}
                    </span>
                  ) : (
                    <span className="text-xs text-slate-400">Not assigned</span>
                  )}
                </div>

                <dl className="space-y-2 text-xs">
                  <div className="flex justify-between gap-2">
                    <dt className="text-slate-400">Rider ID</dt>
                    <dd className="font-mono text-slate-200 truncate max-w-[170px]">
                      {snapshot.assignedRiderId || '—'}
                    </dd>
                  </div>
                  <div className="flex justify-between gap-2">
                    <dt className="text-slate-400">Live position</dt>
                    <dd className="font-mono text-slate-200">
                      {riderOnline && snapshot.riderLocation
                        ? formatCoords(snapshot.riderLocation)
                        : 'Unavailable'}
                    </dd>
                  </div>
                  <div className="flex justify-between gap-2">
                    <dt className="text-slate-400">Last GPS ping</dt>
                    <dd className="text-slate-200">
                      {riderOnline ? formatTimestamp(snapshot.riderLocation?.lastUpdatedAt) : '—'}
                    </dd>
                  </div>
                </dl>
              </div>

              <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-5 space-y-3">
                <h3 className="text-sm font-semibold text-white">Locations</h3>
                <dl className="space-y-2 text-xs">
                  <div className="flex justify-between gap-2">
                    <dt className="text-slate-400">Restaurant</dt>
                    <dd className="font-mono text-slate-200">
                      {formatCoords(snapshot.restaurantLocation)}
                    </dd>
                  </div>
                  <div className="flex justify-between gap-2">
                    <dt className="text-slate-400">Destination</dt>
                    <dd className="font-mono text-slate-200">
                      {formatCoords(snapshot.deliveryLocation)}
                    </dd>
                  </div>
                  <div className="flex justify-between gap-2">
                    <dt className="text-slate-400">Updated</dt>
                    <dd className="text-slate-200">{formatTimestamp(snapshot.updatedAt)}</dd>
                  </div>
                </dl>
              </div>
            </aside>
          </section>
        </>
      ) : null}
    </div>
  );
}
