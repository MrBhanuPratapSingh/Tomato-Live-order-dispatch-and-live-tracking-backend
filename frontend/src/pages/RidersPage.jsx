import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { apiClient } from '../api/client.js';
import {
  AlertIcon,
  ArrowRightIcon,
  CheckCircleIcon,
  RefreshIcon,
  RidersIcon,
  ShieldIcon,
} from '../components/Icons.jsx';
import { useAuth } from '../context/AuthContext.jsx';
import { useRiderHeartbeat } from '../hooks/useRiderHeartbeat.js';

const SHARING_BADGES = {
  stopped: {
    label: 'Stopped',
    classes: 'border-slate-200 bg-slate-100 text-slate-700',
    dot: 'bg-slate-400',
  },
  updating: {
    label: 'Updating',
    classes: 'border-sky-200 bg-sky-50 text-sky-700',
    dot: 'bg-sky-500 animate-pulse',
  },
  sharing: {
    label: 'Sharing',
    classes: 'border-emerald-200 bg-emerald-50 text-emerald-700',
    dot: 'bg-emerald-500 animate-pulse',
  },
  failed: {
    label: 'Failed',
    classes: 'border-red-200 bg-red-50 text-red-700',
    dot: 'bg-red-500',
  },
};

export const OFFERS_POLL_INTERVAL_MS = 5000;

function isAbortError(err) {
  return (
    err?.name === 'AbortError' ||
    err?.name === 'CanceledError' ||
    err?.code === 'ERR_CANCELED'
  );
}

function formatTime(isoString) {
  if (!isoString) {
    return '—';
  }
  const date = new Date(isoString);
  if (Number.isNaN(date.getTime())) {
    return '—';
  }
  return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

export default function RidersPage() {
  const { isAuthenticated, user } = useAuth();
  const [offers, setOffers] = useState([]);
  const [offersLoading, setOffersLoading] = useState(false);
  const [offersError, setOffersError] = useState(null);
  const [actionMessage, setActionMessage] = useState(null);
  const [busyOfferId, setBusyOfferId] = useState(null);

  const offersInFlightRef = useRef(false);
  const offersAbortRef = useRef(null);
  const offersEpochRef = useRef(0);
  const actionEpochRef = useRef(0);
  const actionAbortRefs = useRef(new Set());

  const geolocationAvailable =
    typeof globalThis.navigator?.geolocation?.getCurrentPosition === 'function';
  const [locationMode, setLocationMode] = useState(
    geolocationAvailable ? 'geolocation' : 'manual'
  );
  const [latitude, setLatitude] = useState('');
  const [longitude, setLongitude] = useState('');
  const [pinging, setPinging] = useState(false);
  const [pingError, setPingError] = useState(null);

  const isRider = isAuthenticated && user?.role === 'RIDER' && Boolean(user?.userId);

  const getManualCoords = useCallback(() => {
    if (latitude.trim() === '' || longitude.trim() === '') {
      return null;
    }
    return {
      latitude: Number(latitude),
      longitude: Number(longitude),
    };
  }, [latitude, longitude]);

  const heartbeat = useRiderHeartbeat({
    riderId: user?.userId || null,
    enabled: isRider,
    mode: locationMode,
    getManualCoords,
  });

  const loadOffers = useCallback(
    async ({ silent = false } = {}) => {
      if (!isRider) {
        return;
      }
      if (offersInFlightRef.current) {
        // Prevent overlapping GET /api/riders/{id}/offers requests across polls or clicks.
        return;
      }

      const requestEpoch = offersEpochRef.current;
      const controller = new AbortController();
      offersInFlightRef.current = true;
      offersAbortRef.current = controller;

      if (!silent) {
        setOffersLoading(true);
      }
      try {
        const response = await apiClient.get(
          `/api/riders/${encodeURIComponent(user.userId)}/offers`,
          { signal: controller.signal }
        );
        if (offersEpochRef.current !== requestEpoch) {
          return;
        }
        setOffers(Array.isArray(response?.data?.offers) ? response.data.offers : []);
        setOffersError(null);
      } catch (err) {
        if (isAbortError(err) || offersEpochRef.current !== requestEpoch) {
          return;
        }
        setOffersError(
          err?.response?.data?.message ||
            `Unable to load pending offers (${
              err?.response?.status ? `HTTP ${err.response.status}` : 'network error'
            }).`
        );
      } finally {
        if (offersAbortRef.current === controller) {
          offersAbortRef.current = null;
        }
        if (offersEpochRef.current === requestEpoch) {
          offersInFlightRef.current = false;
          if (!silent) {
            setOffersLoading(false);
          }
        }
      }
    },
    [isRider, user?.userId]
  );

  // Immediately fetch offers and poll every 5 seconds while an authenticated RIDER views this page.
  useEffect(() => {
    if (!isRider) {
      offersEpochRef.current += 1;
      if (offersAbortRef.current) {
        offersAbortRef.current.abort();
        offersAbortRef.current = null;
      }
      offersInFlightRef.current = false;
      setOffers([]);
      setOffersError(null);
      setOffersLoading(false);
      return undefined;
    }

    const currentEpoch = offersEpochRef.current;
    void loadOffers({ silent: false });
    const intervalId = setInterval(() => {
      void loadOffers({ silent: true });
    }, OFFERS_POLL_INTERVAL_MS);

    return () => {
      clearInterval(intervalId);
      if (offersEpochRef.current === currentEpoch) {
        offersEpochRef.current += 1;
      }
      if (offersAbortRef.current) {
        offersAbortRef.current.abort();
        offersAbortRef.current = null;
      }
      offersInFlightRef.current = false;
      setOffersLoading(false);
    };
  }, [isRider, user?.userId, loadOffers]);

  const resetActionRequests = useCallback(() => {
    actionEpochRef.current += 1;
    for (const controller of actionAbortRefs.current) {
      controller.abort();
    }
    actionAbortRefs.current.clear();
  }, []);

  useEffect(() => {
    resetActionRequests();
    setActionMessage(null);
    setLatitude('');
    setLongitude('');
    setPingError(null);
    setPinging(false);
    setBusyOfferId(null);
    return () => {
      resetActionRequests();
    };
  }, [isRider, user?.userId, resetActionRequests]);

  const handleOfferAction = async (offerId, action) => {
    if (!isRider) {
      return;
    }
    const requestEpoch = actionEpochRef.current;
    const controller = new AbortController();
    actionAbortRefs.current.add(controller);

    setBusyOfferId(offerId);
    setActionMessage(null);
    setOffersError(null);
    try {
      await apiClient.post(
        `/api/riders/${encodeURIComponent(user.userId)}/offers/${encodeURIComponent(offerId)}/${action}`,
        undefined,
        { signal: controller.signal }
      );
      if (actionEpochRef.current !== requestEpoch) {
        return;
      }
      // Remove the acted-on offer immediately so it cannot be clicked again while refreshing.
      setOffers((prev) => prev.filter((item) => item.offer_id !== offerId));
      setActionMessage(
        action === 'accept'
          ? 'Offer accepted. Order has been assigned to you.'
          : 'Offer rejected. Fallback dispatch queued.'
      );

      // Abort any stale in-flight poll so the follow-up fetch is guaranteed to run with fresh state.
      offersEpochRef.current += 1;
      if (offersAbortRef.current) {
        offersAbortRef.current.abort();
        offersAbortRef.current = null;
      }
      offersInFlightRef.current = false;
      await loadOffers({ silent: false });
    } catch (err) {
      if (isAbortError(err) || actionEpochRef.current !== requestEpoch) {
        return;
      }
      setOffersError(
        err?.response?.data?.message ||
          `Unable to ${action} offer (HTTP ${err?.response?.status || 'error'}).`
      );
    } finally {
      actionAbortRefs.current.delete(controller);
      if (actionEpochRef.current === requestEpoch) {
        setBusyOfferId(null);
      }
    }
  };

  const handleManualLocationSubmit = async (e) => {
    e.preventDefault();
    if (!isRider) {
      return;
    }
    setPingError(null);
    const latNum = Number(latitude);
    const lngNum = Number(longitude);
    if (
      latitude.trim() === '' ||
      longitude.trim() === '' ||
      !Number.isFinite(latNum) ||
      latNum < -90 ||
      latNum > 90 ||
      !Number.isFinite(lngNum) ||
      lngNum < -180 ||
      lngNum > 180
    ) {
      setPingError('Enter valid latitude (-90 to 90) and longitude (-180 to 180).');
      return;
    }

    const requestEpoch = actionEpochRef.current;
    const controller = new AbortController();
    actionAbortRefs.current.add(controller);

    setPinging(true);
    try {
      const response = await apiClient.post(
        `/api/riders/${encodeURIComponent(user.userId)}/location`,
        { latitude: latNum, longitude: lngNum },
        { signal: controller.signal }
      );
      if (actionEpochRef.current !== requestEpoch) {
        return;
      }
      heartbeat.recordManualPingSuccess(response.data);
    } catch (err) {
      if (isAbortError(err) || actionEpochRef.current !== requestEpoch) {
        return;
      }
      setPingError(
        err?.response?.data?.message ||
          `Location update failed (HTTP ${err?.response?.status || 'error'}).`
      );
    } finally {
      actionAbortRefs.current.delete(controller);
      if (actionEpochRef.current === requestEpoch) {
        setPinging(false);
      }
    }
  };

  if (!isAuthenticated) {
    return (
      <div className="mx-auto max-w-lg rounded-2xl border border-slate-200 bg-white p-8 text-center shadow-xs">
        <div className="mx-auto inline-flex h-12 w-12 items-center justify-center rounded-xl border border-slate-200 bg-slate-50 text-slate-500">
          <RidersIcon className="h-6 w-6" />
        </div>
        <h1 className="mt-4 text-lg font-bold text-slate-900">Sign in for Rider Operations</h1>
        <p className="mt-1.5 text-sm text-slate-600">
          Rider offers and live GPS sharing require an authenticated RIDER account.
        </p>
        <Link
          to="/login"
          state={{ from: '/riders' }}
          className="mt-5 inline-flex items-center gap-2 rounded-xl bg-red-600 px-5 py-2.5 text-sm font-semibold text-white shadow-xs transition hover:bg-red-700"
        >
          Sign in
          <ArrowRightIcon className="h-4 w-4" />
        </Link>
      </div>
    );
  }

  if (!isRider) {
    return (
      <div className="space-y-6">
        <div className="space-y-1">
          <h1 className="text-2xl font-bold tracking-tight text-slate-900">Riders</h1>
          <p className="text-sm text-slate-600">
            Rider location and dispatch offer overview backed by existing APIs.
          </p>
        </div>

        <div className="rounded-2xl border border-slate-200 bg-white p-8 shadow-xs">
          <div className="flex items-start gap-3">
            <span className="inline-flex h-10 w-10 shrink-0 items-center justify-center rounded-xl border border-amber-200 bg-amber-50 text-amber-600">
              <ShieldIcon className="h-5 w-5" />
            </span>
            <div className="space-y-2">
              <h2 className="text-base font-bold text-slate-900">
                No fleet-wide rider list endpoint available
              </h2>
              <p className="text-sm leading-relaxed text-slate-600">
                The backend enforces strict least-privilege access on rider endpoints:{' '}
                <code className="font-mono text-xs text-slate-800">
                  GET /api/riders/&#123;id&#125;/offers
                </code>{' '}
                and{' '}
                <code className="font-mono text-xs text-slate-800">
                  POST /api/riders/&#123;id&#125;/location
                </code>{' '}
                are accessible only by the owning <code className="font-semibold">RIDER</code>{' '}
                account. To inspect an assigned rider&apos;s live online/offline status and GPS
                coordinates, open the order&apos;s live tracking view.
              </p>
              <Link
                to="/tracking"
                className="inline-flex items-center gap-1.5 pt-2 text-xs font-semibold text-red-600 hover:text-red-700"
              >
                Open Live Tracking
                <ArrowRightIcon className="h-3.5 w-3.5" />
              </Link>
            </div>
          </div>
        </div>
      </div>
    );
  }

  const sharingBadge = SHARING_BADGES[heartbeat.sharingState] || SHARING_BADGES.stopped;
  const heartbeatRunning = heartbeat.sharingState !== 'stopped' && heartbeat.isActive;

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div className="space-y-1">
          <h1 className="text-2xl font-bold tracking-tight text-slate-900">Rider Console</h1>
          <p className="font-mono text-xs text-slate-500">Rider ID: {user.userId}</p>
        </div>
        <button
          type="button"
          onClick={() => loadOffers({ silent: false })}
          disabled={offersLoading}
          className="inline-flex items-center gap-1.5 rounded-xl border border-slate-200 bg-white px-4 py-2 text-xs font-semibold text-slate-700 shadow-xs transition hover:bg-slate-50 disabled:opacity-50"
        >
          <RefreshIcon className={`h-3.5 w-3.5 ${offersLoading ? 'animate-spin' : ''}`} />
          Refresh Offers
        </button>
      </div>

      {actionMessage ? (
        <div className="flex items-center gap-2 rounded-xl border border-emerald-200 bg-emerald-50 px-4 py-3 text-sm font-medium text-emerald-800">
          <CheckCircleIcon className="h-4 w-4 shrink-0 text-emerald-600" />
          <span>{actionMessage}</span>
        </div>
      ) : null}

      {offersError ? (
        <div
          role="alert"
          className="flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-700"
        >
          <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
          <span>{offersError}</span>
        </div>
      ) : null}

      <div className="grid gap-6 lg:grid-cols-2">
        {/* Pending Offers */}
        <section className="rounded-2xl border border-slate-200 bg-white shadow-xs">
          <div className="flex items-center justify-between border-b border-slate-200 px-6 py-4">
            <div>
              <h2 className="text-base font-bold text-slate-900">Pending Dispatch Offers</h2>
              <p className="text-xs text-slate-500">
                Auto-refreshes every 5s via{' '}
                <code className="font-mono text-slate-700">GET /api/riders/&#123;id&#125;/offers</code>{' '}
                · offers expire 30s after creation
              </p>
            </div>
            <span className="rounded-full border border-slate-200 bg-slate-50 px-2.5 py-0.5 text-xs font-semibold text-slate-700">
              {offers.length}
            </span>
          </div>

          {offersLoading ? (
            <div className="space-y-2.5 p-6">
              <div className="h-14 animate-pulse rounded-xl bg-slate-100" />
              <div className="h-14 animate-pulse rounded-xl bg-slate-100" />
            </div>
          ) : offers.length === 0 ? (
            <div className="px-6 py-10 text-center text-xs text-slate-500">
              No active dispatch offers right now. Start GPS sharing to send automatic 5-second
              location updates and keep your 60-second online TTL refreshed.
            </div>
          ) : (
            <ul className="divide-y divide-slate-100">
              {offers.map((offer) => (
                <li
                  key={offer.offer_id}
                  className="flex flex-wrap items-center justify-between gap-3 px-6 py-4"
                >
                  <div className="min-w-0 space-y-1">
                    <div className="truncate font-mono text-xs font-semibold text-slate-900">
                      Order: {offer.order_id}
                    </div>
                    <div className="truncate font-mono text-[11px] text-slate-500">
                      Offer: {offer.offer_id}
                    </div>
                    {offer.expires_at || offer.expiresAt ? (
                      <div className="text-[11px] font-medium text-amber-700">
                        Expires: {formatTime(offer.expires_at || offer.expiresAt)}
                      </div>
                    ) : null}
                  </div>
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      disabled={busyOfferId === offer.offer_id}
                      onClick={() => handleOfferAction(offer.offer_id, 'reject')}
                      className="rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs font-semibold text-slate-700 transition hover:bg-slate-50 disabled:opacity-50"
                    >
                      Reject
                    </button>
                    <button
                      type="button"
                      disabled={busyOfferId === offer.offer_id}
                      onClick={() => handleOfferAction(offer.offer_id, 'accept')}
                      className="rounded-lg bg-red-600 px-3 py-1.5 text-xs font-semibold text-white shadow-xs transition hover:bg-red-700 disabled:opacity-50"
                    >
                      Accept
                    </button>
                  </div>
                </li>
              ))}
            </ul>
          )}
        </section>

        {/* Automatic 5s GPS Heartbeat + Manual Fallback */}
        <section className="space-y-5 rounded-2xl border border-slate-200 bg-white p-6 shadow-xs">
          <div className="flex flex-wrap items-start justify-between gap-3">
            <div>
              <h2 className="text-base font-bold text-slate-900">Live GPS Heartbeat (5s)</h2>
              <p className="mt-1 text-xs text-slate-500">
                Sends{' '}
                <code className="font-mono text-slate-700">
                  POST /api/riders/&#123;id&#125;/location
                </code>{' '}
                every 5 seconds while sharing is active.
              </p>
            </div>
            <span
              data-testid="gps-sharing-badge"
              className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs font-semibold ${sharingBadge.classes}`}
            >
              <span className={`h-2 w-2 rounded-full ${sharingBadge.dot}`} />
              {sharingBadge.label}
            </span>
          </div>

          {/* Coordinate Source Selector */}
          <div className="flex flex-wrap items-center gap-2 rounded-xl border border-slate-200 bg-slate-50 p-1.5">
            <button
              type="button"
              disabled={!geolocationAvailable || heartbeatRunning}
              onClick={() => setLocationMode('geolocation')}
              className={`flex-1 rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
                locationMode === 'geolocation'
                  ? 'bg-white text-slate-900 shadow-xs'
                  : 'text-slate-600 hover:text-slate-900'
              } disabled:cursor-not-allowed disabled:opacity-50`}
            >
              Browser GPS
            </button>
            <button
              type="button"
              disabled={heartbeatRunning}
              onClick={() => setLocationMode('manual')}
              className={`flex-1 rounded-lg px-3 py-1.5 text-xs font-semibold transition ${
                locationMode === 'manual'
                  ? 'bg-white text-slate-900 shadow-xs'
                  : 'text-slate-600 hover:text-slate-900'
              } disabled:cursor-not-allowed disabled:opacity-50`}
            >
              Manual Coordinates
            </button>
          </div>

          {!geolocationAvailable ? (
            <p className="text-xs text-amber-700">
              Browser geolocation is unavailable in this environment. Use manual latitude/longitude
              coordinates below as a fallback.
            </p>
          ) : null}

          {locationMode === 'manual' ? (
            <p className="text-[11px] text-slate-500">
              Manual mode sends the exact coordinates entered below (not live browser GPS).
            </p>
          ) : null}

          {/* Start / Stop Control */}
          <div className="flex flex-wrap gap-3">
            {heartbeatRunning ? (
              <button
                type="button"
                onClick={heartbeat.stop}
                className="flex-1 rounded-xl border border-slate-300 bg-white px-4 py-2.5 text-sm font-semibold text-slate-800 shadow-xs transition hover:bg-slate-50"
              >
                Stop GPS Sharing
              </button>
            ) : (
              <button
                type="button"
                onClick={heartbeat.start}
                className="flex-1 rounded-xl bg-red-600 px-4 py-2.5 text-sm font-semibold text-white shadow-xs transition hover:bg-red-700"
              >
                Start GPS Sharing
              </button>
            )}
          </div>

          {/* Honest Backend-Confirmed Status */}
          <dl className="divide-y divide-slate-100 rounded-xl border border-slate-200 bg-slate-50/70 px-4 text-xs">
            <div className="flex items-center justify-between gap-2 py-2.5">
              <dt className="text-slate-500">Presence (backend-confirmed)</dt>
              <dd>
                {heartbeat.isConfirmedOnline ? (
                  <span className="inline-flex items-center gap-1.5 font-semibold text-emerald-700">
                    <span className="h-1.5 w-1.5 rounded-full bg-emerald-500" />
                    Online (within 60s TTL)
                  </span>
                ) : (
                  <span className="font-semibold text-slate-500">
                    {heartbeat.lastSuccessAt ? 'Offline (60s TTL expired)' : 'Not confirmed yet'}
                  </span>
                )}
              </dd>
            </div>
            <div className="flex items-center justify-between gap-2 py-2.5">
              <dt className="text-slate-500">Last successful ping</dt>
              <dd className="font-medium text-slate-800" data-testid="last-ping-time">
                {formatTime(heartbeat.lastSuccessAt)}
              </dd>
            </div>
            <div className="flex items-center justify-between gap-2 py-2.5">
              <dt className="text-slate-500">Last confirmed coords</dt>
              <dd className="font-mono font-medium text-slate-800">
                {heartbeat.lastConfirmedCoords
                  ? `${heartbeat.lastConfirmedCoords.latitude.toFixed(5)}, ${heartbeat.lastConfirmedCoords.longitude.toFixed(5)}`
                  : '—'}
                {heartbeat.lastSource === 'manual' && heartbeat.lastConfirmedCoords ? (
                  <span className="ml-1.5 font-sans text-[10px] font-medium text-slate-500">
                    (manual)
                  </span>
                ) : null}
              </dd>
            </div>
          </dl>

          {heartbeat.error ? (
            <div
              role="alert"
              className="flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-3.5 py-2.5 text-xs text-red-700"
            >
              <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
              <span>{heartbeat.error}</span>
            </div>
          ) : null}

          {/* Manual Single-Shot Ping / Fallback Coordinates */}
          <form
            onSubmit={handleManualLocationSubmit}
            className="space-y-3 border-t border-slate-100 pt-4"
          >
            <h3 className="text-xs font-bold uppercase tracking-wide text-slate-600">
              Manual Coordinates / One-Time Ping
            </h3>

            {pingError ? (
              <div
                role="alert"
                className="flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-3.5 py-2 text-xs text-red-700"
              >
                <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
                <span>{pingError}</span>
              </div>
            ) : null}

            <div className="grid gap-3 sm:grid-cols-2">
              <div>
                <label htmlFor="rider-lat" className="block text-xs font-semibold text-slate-700">
                  Latitude
                </label>
                <input
                  id="rider-lat"
                  type="number"
                  step="any"
                  required
                  value={latitude}
                  onChange={(e) => setLatitude(e.target.value)}
                  placeholder="28.6315"
                  className="mt-1 w-full rounded-xl border border-slate-300 px-3 py-2 font-mono text-sm text-slate-900 focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
                />
              </div>
              <div>
                <label htmlFor="rider-lng" className="block text-xs font-semibold text-slate-700">
                  Longitude
                </label>
                <input
                  id="rider-lng"
                  type="number"
                  step="any"
                  required
                  value={longitude}
                  onChange={(e) => setLongitude(e.target.value)}
                  placeholder="77.2167"
                  className="mt-1 w-full rounded-xl border border-slate-300 px-3 py-2 font-mono text-sm text-slate-900 focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
                />
              </div>
            </div>

            <button
              type="submit"
              disabled={pinging}
              className="w-full rounded-xl border border-slate-200 bg-white px-4 py-2 text-xs font-semibold text-slate-800 shadow-xs transition hover:bg-slate-50 disabled:opacity-50"
            >
              {pinging ? 'Updating Location...' : 'Send GPS Ping'}
            </button>
          </form>

          <p className="text-[11px] text-slate-500">
            Rider capacity is managed in PostgreSQL (
            <code className="font-mono">rider_dispatch_profiles</code>); no standalone rider
            capacity read endpoint is exposed.
          </p>
        </section>
      </div>
    </div>
  );
}
