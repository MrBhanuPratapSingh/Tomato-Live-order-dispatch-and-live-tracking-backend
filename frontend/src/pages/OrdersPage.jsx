import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { apiClient } from '../api/client.js';
import DeliveryLocationPicker, { EMPTY_DELIVERY_LOCATION } from '../components/DeliveryLocationPicker.jsx';
import { AlertIcon, ArrowRightIcon, CheckCircleIcon, OrdersIcon } from '../components/Icons.jsx';
import { OrderStatusBadge, PaymentStatusBadge } from '../components/StatusBadge.jsx';
import { useAuth } from '../context/AuthContext.jsx';
import { isValidCoordinates } from '../utils/mapUtils.js';
import { loadRecentOrders, upsertRecentOrder } from '../utils/recentOrders.js';

function createIdempotencyKey() {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `ord-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function formatDateTime(value) {
  if (!value) {
    return '—';
  }
  const date = new Date(value);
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

function getAllowedStatusOptions(role, status) {
  if (role === 'RESTAURANT') {
    if (status === 'PLACED') return ['ACCEPTED'];
    if (status === 'ACCEPTED') return ['READY'];
  }
  if (role === 'RIDER') {
    if (status === 'READY') return ['PICKED_UP'];
    if (status === 'PICKED_UP') return ['DELIVERED'];
  }
  return [];
}

export default function OrdersPage() {
  const { isAuthenticated, user } = useAuth();
  const activeUserId = isAuthenticated ? user?.userId : null;
  const [recentOrders, setRecentOrders] = useState(() => loadRecentOrders(activeUserId));
  const [lookupId, setLookupId] = useState('');
  const [activeOrder, setActiveOrder] = useState(null);
  const [lookupLoading, setLookupLoading] = useState(false);
  const [lookupError, setLookupError] = useState(null);
  const [actionMessage, setActionMessage] = useState(null);
  const [actionError, setActionError] = useState(null);
  const [actionLoading, setActionLoading] = useState(false);

  // Customer order creation form state (real POST /api/orders with Idempotency-Key)
  const [restaurants, setRestaurants] = useState([]);
  const [restaurantsLoading, setRestaurantsLoading] = useState(false);
  const [restaurantsError, setRestaurantsError] = useState(null);
  const [restaurantId, setRestaurantId] = useState('');
  const [totalAmount, setTotalAmount] = useState('');
  const [deliveryLocation, setDeliveryLocation] = useState(EMPTY_DELIVERY_LOCATION);
  const [locationResetCounter, setLocationResetCounter] = useState(0);
  const [creating, setCreating] = useState(false);
  const [createError, setCreateError] = useState(null);
  const requestEpochRef = useRef(0);
  const activeAbortRefs = useRef(new Set());

  const cancelPendingRequests = useCallback(() => {
    requestEpochRef.current += 1;
    for (const controller of activeAbortRefs.current) {
      controller.abort();
    }
    activeAbortRefs.current.clear();
  }, []);

  useEffect(() => {
    cancelPendingRequests();
    setRecentOrders(loadRecentOrders(activeUserId));
    setLookupId('');
    setActiveOrder(null);
    setLookupLoading(false);
    setLookupError(null);
    setActionLoading(false);
    setActionMessage(null);
    setActionError(null);
    setRestaurants([]);
    setRestaurantsLoading(false);
    setRestaurantsError(null);
    setRestaurantId('');
    setTotalAmount('');
    setDeliveryLocation(EMPTY_DELIVERY_LOCATION);
    setCreating(false);
    setCreateError(null);
    return () => {
      cancelPendingRequests();
    };
  }, [activeUserId, cancelPendingRequests]);

  const loadRestaurants = useCallback(async () => {
    if (!activeUserId || user?.role !== 'CUSTOMER') {
      return;
    }
    const requestEpoch = requestEpochRef.current;
    const controller = new AbortController();
    activeAbortRefs.current.add(controller);

    setRestaurantsLoading(true);
    setRestaurantsError(null);
    try {
      const response = await apiClient.get('/api/restaurants', {
        signal: controller.signal,
      });
      if (requestEpochRef.current !== requestEpoch) {
        return;
      }
      const list = Array.isArray(response?.data) ? response.data : [];
      setRestaurants(list);
      setRestaurantId((current) =>
        current && list.some((item) => item.id === current) ? current : ''
      );
    } catch (err) {
      if (isAbortError(err) || requestEpochRef.current !== requestEpoch) {
        return;
      }
      setRestaurants([]);
      setRestaurantId('');
      setRestaurantsError(
        err?.response?.data?.message ||
          `Unable to load restaurants (HTTP ${err?.response?.status || 'network error'}).`
      );
    } finally {
      activeAbortRefs.current.delete(controller);
      if (requestEpochRef.current === requestEpoch) {
        setRestaurantsLoading(false);
      }
    }
  }, [activeUserId, user?.role]);

  useEffect(() => {
    if (activeUserId && user?.role === 'CUSTOMER') {
      void loadRestaurants();
    }
  }, [activeUserId, user?.role, loadRestaurants]);

  const isAbortError = (err) =>
    err?.name === 'AbortError' || err?.name === 'CanceledError' || err?.code === 'ERR_CANCELED';

  const syncRecent = (order, ownerUserId = activeUserId) => {
    if (!ownerUserId) {
      return;
    }
    upsertRecentOrder(
      {
        orderId: order.orderId,
        status: order.status,
        totalAmount: order.totalAmount,
        restaurantId: order.restaurantId,
        customerId: order.customerId,
        updatedAt: order.createdAt || new Date().toISOString(),
      },
      ownerUserId
    );
    setRecentOrders(loadRecentOrders(ownerUserId));
  };

  const fetchOrderById = async (id) => {
    const trimmed = id.trim();
    if (!trimmed || !activeUserId) {
      return;
    }
    const requestEpoch = requestEpochRef.current;
    const ownerUserId = activeUserId;
    const controller = new AbortController();
    activeAbortRefs.current.add(controller);

    setLookupLoading(true);
    setLookupError(null);
    setActionMessage(null);
    setActionError(null);
    try {
      const response = await apiClient.get(`/api/orders/${encodeURIComponent(trimmed)}`, {
        signal: controller.signal,
      });
      if (requestEpochRef.current !== requestEpoch) {
        return;
      }
      setActiveOrder(response.data);
      syncRecent(response.data, ownerUserId);
    } catch (err) {
      if (isAbortError(err) || requestEpochRef.current !== requestEpoch) {
        return;
      }
      setActiveOrder(null);
      setLookupError(
        err?.response?.data?.message ||
          `Unable to load order (HTTP ${err?.response?.status || 'network error'}).`
      );
    } finally {
      activeAbortRefs.current.delete(controller);
      if (requestEpochRef.current === requestEpoch) {
        setLookupLoading(false);
      }
    }
  };

  const handleLookupSubmit = (e) => {
    e.preventDefault();
    fetchOrderById(lookupId);
  };

  const handleStatusUpdate = async (nextStatus) => {
    if (!activeOrder?.orderId || !activeUserId) {
      return;
    }
    const requestEpoch = requestEpochRef.current;
    const ownerUserId = activeUserId;
    const controller = new AbortController();
    activeAbortRefs.current.add(controller);

    setActionLoading(true);
    setActionMessage(null);
    setActionError(null);
    try {
      const response = await apiClient.post(
        `/api/orders/${encodeURIComponent(activeOrder.orderId)}/status`,
        { status: nextStatus },
        { signal: controller.signal }
      );
      if (requestEpochRef.current !== requestEpoch) {
        return;
      }
      setActiveOrder(response.data);
      syncRecent(response.data, ownerUserId);
      setActionMessage(`Order transitioned to ${response.data.status}.`);
    } catch (err) {
      if (isAbortError(err) || requestEpochRef.current !== requestEpoch) {
        return;
      }
      setActionError(
        err?.response?.data?.message || `Status update failed (HTTP ${err?.response?.status || 'error'}).`
      );
    } finally {
      activeAbortRefs.current.delete(controller);
      if (requestEpochRef.current === requestEpoch) {
        setActionLoading(false);
      }
    }
  };

  const handleDispatch = async () => {
    if (!activeOrder?.orderId || !activeUserId) {
      return;
    }
    const requestEpoch = requestEpochRef.current;
    const controller = new AbortController();
    activeAbortRefs.current.add(controller);

    setActionLoading(true);
    setActionMessage(null);
    setActionError(null);
    try {
      await apiClient.post(
        `/api/orders/${encodeURIComponent(activeOrder.orderId)}/dispatch`,
        undefined,
        { signal: controller.signal }
      );
      if (requestEpochRef.current !== requestEpoch) {
        return;
      }
      setActionMessage('Dispatch event queued for rider assignment.');
    } catch (err) {
      if (isAbortError(err) || requestEpochRef.current !== requestEpoch) {
        return;
      }
      setActionError(
        err?.response?.data?.message || `Dispatch request failed (HTTP ${err?.response?.status || 'error'}).`
      );
    } finally {
      activeAbortRefs.current.delete(controller);
      if (requestEpochRef.current === requestEpoch) {
        setActionLoading(false);
      }
    }
  };

  const handleCreateOrder = async (e) => {
    e.preventDefault();
    setCreateError(null);
    setActionMessage(null);
    const amountNum = Number(totalAmount);
    const latNum = deliveryLocation.latitude;
    const lngNum = deliveryLocation.longitude;

    if (!restaurantId.trim() || !restaurants.some((item) => item.id === restaurantId)) {
      setCreateError('Please select a restaurant from the list.');
      return;
    }
    if (!Number.isFinite(amountNum) || amountNum <= 0) {
      setCreateError('Enter a valid positive total amount.');
      return;
    }
    if (!isValidCoordinates(latNum, lngNum)) {
      setCreateError('Please select a valid delivery location on the map.');
      return;
    }
    if (!deliveryLocation.address.trim()) {
      setCreateError('Delivery address is required.');
      return;
    }
    if (!deliveryLocation.confirmed) {
      setCreateError('Please confirm your delivery location before placing the order.');
      return;
    }

    if (!activeUserId) {
      return;
    }
    const requestEpoch = requestEpochRef.current;
    const ownerUserId = activeUserId;
    const controller = new AbortController();
    activeAbortRefs.current.add(controller);

    setCreating(true);
    try {
      const response = await apiClient.post(
        '/api/orders',
        {
          restaurantId: restaurantId.trim(),
          totalAmount: amountNum,
          deliveryAddress: deliveryLocation.address.trim(),
          deliveryLatitude: latNum,
          deliveryLongitude: lngNum,
        },
        {
          headers: {
            'Idempotency-Key': createIdempotencyKey(),
          },
          signal: controller.signal,
        }
      );
      if (requestEpochRef.current !== requestEpoch) {
        return;
      }
      setActiveOrder(response.data);
      setLookupId(response.data.orderId);
      syncRecent(response.data, ownerUserId);
      setActionMessage('Order placed successfully with status PLACED (payment pending).');
      setTotalAmount('');
      setDeliveryLocation(EMPTY_DELIVERY_LOCATION);
      setLocationResetCounter((count) => count + 1);
    } catch (err) {
      if (isAbortError(err) || requestEpochRef.current !== requestEpoch) {
        return;
      }
      setCreateError(
        err?.response?.data?.message || `Order creation failed (HTTP ${err?.response?.status || 'error'}).`
      );
    } finally {
      activeAbortRefs.current.delete(controller);
      if (requestEpochRef.current === requestEpoch) {
        setCreating(false);
      }
    }
  };

  if (!isAuthenticated) {
    return (
      <div className="mx-auto max-w-lg rounded-2xl border border-slate-200 bg-white p-8 text-center shadow-xs">
        <div className="mx-auto inline-flex h-12 w-12 items-center justify-center rounded-xl border border-slate-200 bg-slate-50 text-slate-500">
          <OrdersIcon className="h-6 w-6" />
        </div>
        <h1 className="mt-4 text-lg font-bold text-slate-900">Sign in to manage orders</h1>
        <p className="mt-1.5 text-sm text-slate-600">
          Order lookup, creation, status transitions, and dispatch require JWT authentication.
        </p>
        <Link
          to="/login"
          state={{ from: '/orders' }}
          className="mt-5 inline-flex items-center gap-2 rounded-xl bg-red-600 px-5 py-2.5 text-sm font-semibold text-white shadow-xs transition hover:bg-red-700"
        >
          Sign in
          <ArrowRightIcon className="h-4 w-4" />
        </Link>
      </div>
    );
  }

  const cachedMeta = activeOrder
    ? recentOrders.find((item) => item.orderId === activeOrder.orderId)
    : null;
  const nextStatuses = activeOrder ? getAllowedStatusOptions(user?.role, activeOrder.status) : [];
  const canDispatch =
    activeOrder?.status === 'READY' && (user?.role === 'RESTAURANT' || user?.role === 'ADMIN');
  const canTrack = user?.role === 'CUSTOMER' || user?.role === 'ADMIN';

  return (
    <div className="space-y-6">
      <div className="space-y-1">
        <h1 className="text-2xl font-bold tracking-tight text-slate-900">Orders</h1>
        <p className="text-sm text-slate-600">
          Look up authorized orders, inspect status, trigger dispatch, and place new customer orders
          via existing backend APIs.
        </p>
      </div>

      {/* Order Lookup */}
      <section className="rounded-2xl border border-slate-200 bg-white p-6 shadow-xs">
        <h2 className="text-base font-bold text-slate-900">Look Up Order by ID</h2>
        <p className="mt-1 text-xs text-slate-500">
          Calls <code className="font-mono text-slate-700">GET /api/orders/&#123;id&#125;</code>{' '}
          with your Bearer JWT. There is no bulk orders list endpoint in the current backend.
        </p>
        <form onSubmit={handleLookupSubmit} className="mt-4 flex flex-col gap-3 sm:flex-row">
          <input
            type="text"
            value={lookupId}
            onChange={(e) => setLookupId(e.target.value)}
            placeholder="Enter order UUID"
            aria-label="Order UUID"
            className="flex-1 rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 font-mono text-sm text-slate-900 placeholder-slate-400 focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
          />
          <button
            type="submit"
            disabled={lookupLoading || !lookupId.trim()}
            className="rounded-xl bg-red-600 px-5 py-2.5 text-sm font-semibold text-white shadow-xs transition hover:bg-red-700 disabled:cursor-not-allowed disabled:opacity-50"
          >
            {lookupLoading ? 'Loading...' : 'Load Order'}
          </button>
        </form>

        {lookupError ? (
          <div
            role="alert"
            className="mt-4 flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-3.5 py-2.5 text-sm text-red-700"
          >
            <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
            <span>{lookupError}</span>
          </div>
        ) : null}
      </section>

      {actionMessage ? (
        <div className="flex items-center gap-2 rounded-xl border border-emerald-200 bg-emerald-50 px-4 py-3 text-sm font-medium text-emerald-800">
          <CheckCircleIcon className="h-4 w-4 shrink-0 text-emerald-600" />
          <span>{actionMessage}</span>
        </div>
      ) : null}

      {actionError ? (
        <div
          role="alert"
          className="flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-700"
        >
          <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
          <span>{actionError}</span>
        </div>
      ) : null}

      {/* Active Order Detail Card */}
      {activeOrder ? (
        <section className="rounded-2xl border border-slate-200 bg-white p-6 shadow-xs">
          <div className="flex flex-wrap items-start justify-between gap-4 border-b border-slate-100 pb-4">
            <div className="space-y-1">
              <div className="flex flex-wrap items-center gap-2">
                <OrderStatusBadge status={activeOrder.status} />
                {cachedMeta?.paymentStatus ? (
                  <PaymentStatusBadge status={cachedMeta.paymentStatus} />
                ) : null}
              </div>
              <h3 className="break-all font-mono text-sm font-semibold text-slate-900">
                {activeOrder.orderId}
              </h3>
            </div>

            <div className="flex flex-wrap items-center gap-2">
              {nextStatuses.map((status) => (
                <button
                  key={status}
                  type="button"
                  disabled={actionLoading}
                  onClick={() => handleStatusUpdate(status)}
                  className="rounded-lg border border-slate-200 bg-white px-3.5 py-2 text-xs font-semibold text-slate-800 shadow-xs transition hover:border-red-200 hover:bg-red-50 hover:text-red-700 disabled:opacity-50"
                >
                  Mark {status.replace(/_/g, ' ')}
                </button>
              ))}
              {canDispatch ? (
                <button
                  type="button"
                  disabled={actionLoading}
                  onClick={handleDispatch}
                  className="rounded-lg border border-amber-200 bg-amber-50 px-3.5 py-2 text-xs font-semibold text-amber-800 transition hover:bg-amber-100 disabled:opacity-50"
                >
                  Trigger Dispatch
                </button>
              ) : null}
              {canTrack ? (
                <Link
                  to={`/orders/${encodeURIComponent(activeOrder.orderId)}/track`}
                  className="inline-flex items-center gap-1.5 rounded-lg bg-red-600 px-3.5 py-2 text-xs font-semibold text-white shadow-xs transition hover:bg-red-700"
                >
                  Live Track
                  <ArrowRightIcon className="h-3.5 w-3.5" />
                </Link>
              ) : null}
            </div>
          </div>

          <dl className="mt-4 grid gap-4 text-sm sm:grid-cols-2 lg:grid-cols-3">
            <div>
              <dt className="text-xs font-medium text-slate-500">Order Amount</dt>
              <dd className="mt-0.5 font-semibold text-slate-900">
                {activeOrder.totalAmount != null ? `₹${Number(activeOrder.totalAmount).toFixed(2)}` : '—'}
              </dd>
            </div>
            <div>
              <dt className="text-xs font-medium text-slate-500">Created At</dt>
              <dd className="mt-0.5 font-medium text-slate-800">
                {formatDateTime(activeOrder.createdAt)}
              </dd>
            </div>
            <div>
              <dt className="text-xs font-medium text-slate-500">Assigned Rider</dt>
              <dd className="mt-0.5 truncate font-mono text-xs text-slate-800">
                {cachedMeta?.assignedRiderId || 'Not yet loaded (see Live Tracking)'}
              </dd>
            </div>
            <div>
              <dt className="text-xs font-medium text-slate-500">Customer ID</dt>
              <dd className="mt-0.5 truncate font-mono text-xs text-slate-800">
                {activeOrder.customerId || '—'}
              </dd>
            </div>
            <div>
              <dt className="text-xs font-medium text-slate-500">Restaurant ID</dt>
              <dd className="mt-0.5 truncate font-mono text-xs text-slate-800">
                {activeOrder.restaurantId || '—'}
              </dd>
            </div>
            <div>
              <dt className="text-xs font-medium text-slate-500">Delivery Address</dt>
              <dd className="mt-0.5 text-xs text-slate-800">
                {activeOrder.deliveryAddress || '—'}
              </dd>
            </div>
          </dl>

          {!cachedMeta?.paymentStatus ? (
            <p className="mt-4 rounded-xl border border-slate-200 bg-slate-50 px-3.5 py-2 text-xs text-slate-600">
              Payment status is not returned by <code>GET /api/orders/&#123;id&#125;</code>. Check{' '}
              <Link to="/support" className="font-semibold text-red-600 hover:text-red-700">
                Support
              </Link>{' '}
              for verified payment status (<code>CUSTOMER</code> / <code>ADMIN</code>).
            </p>
          ) : null}
        </section>
      ) : null}

      {/* Customer-only Create Order Panel */}
      {user?.role === 'CUSTOMER' ? (
        <section className="rounded-2xl border border-slate-200 bg-white p-6 shadow-xs">
          <h2 className="text-base font-bold text-slate-900">Place a New Order</h2>
          <p className="mt-1 text-xs text-slate-500">
            Calls <code className="font-mono text-slate-700">POST /api/orders</code> with an
            auto-generated <code className="font-mono text-slate-700">Idempotency-Key</code>. New
            orders start as <code className="font-mono text-slate-700">PLACED</code> with{' '}
            <code className="font-mono text-slate-700">payment_status=PENDING</code>.
          </p>

          {createError ? (
            <div
              role="alert"
              className="mt-4 flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-3.5 py-2.5 text-sm text-red-700"
            >
              <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
              <span>{createError}</span>
            </div>
          ) : null}

          <form onSubmit={handleCreateOrder} className="mt-4 grid gap-4 sm:grid-cols-2">
            <div>
              <label htmlFor="order-restaurant-id" className="block text-xs font-semibold text-slate-700">
                Restaurant
              </label>
              <select
                id="order-restaurant-id"
                required
                value={restaurantId}
                onChange={(e) => {
                  setRestaurantId(e.target.value);
                  if (createError) {
                    setCreateError(null);
                  }
                }}
                disabled={creating || restaurantsLoading || restaurants.length === 0}
                className="mt-1 w-full rounded-xl border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100 disabled:cursor-not-allowed disabled:bg-slate-50 disabled:text-slate-500"
              >
                {restaurantsLoading ? (
                  <option value="">Loading restaurants...</option>
                ) : restaurants.length === 0 ? (
                  <option value="">No restaurants available</option>
                ) : (
                  <>
                    <option value="">Select a restaurant</option>
                    {restaurants.map((restaurant) => (
                      <option key={restaurant.id} value={restaurant.id}>
                        {restaurant.name}
                        {restaurant.locationConfigured === false ? ' (pickup location not set)' : ''}
                      </option>
                    ))}
                  </>
                )}
              </select>
              {restaurantsError ? (
                <div className="mt-1.5 flex items-center justify-between gap-2 text-xs text-red-700" role="alert">
                  <span>{restaurantsError}</span>
                  <button
                    type="button"
                    onClick={() => void loadRestaurants()}
                    className="shrink-0 font-semibold text-red-700 underline hover:text-red-800"
                  >
                    Retry
                  </button>
                </div>
              ) : !restaurantsLoading && restaurants.length === 0 ? (
                <p className="mt-1.5 text-xs text-slate-500">
                  No restaurants are currently registered. Ask a restaurant account to register before placing an order.
                </p>
              ) : null}
            </div>
            <div>
              <label htmlFor="order-amount" className="block text-xs font-semibold text-slate-700">
                Total Amount
              </label>
              <input
                id="order-amount"
                type="number"
                step="0.01"
                min="0.01"
                required
                value={totalAmount}
                onChange={(e) => setTotalAmount(e.target.value)}
                placeholder="299.00"
                className="mt-1 w-full rounded-xl border border-slate-300 px-3 py-2 text-sm text-slate-900 focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
              />
            </div>
            <div className="sm:col-span-2">
              <DeliveryLocationPicker
                value={deliveryLocation}
                onChange={(nextLocation) => {
                  setDeliveryLocation(nextLocation);
                  if (createError) {
                    setCreateError(null);
                  }
                }}
                disabled={creating}
                resetKey={`${activeUserId || 'anon'}:${locationResetCounter}`}
              />
            </div>
            <div className="sm:col-span-2 flex flex-col-reverse items-stretch gap-2 sm:flex-row sm:items-center sm:justify-end">
              {!restaurantId ? (
                <span className="text-xs text-slate-500">
                  Select a restaurant and confirm your delivery location to place an order.
                </span>
              ) : !deliveryLocation.confirmed ? (
                <span className="text-xs text-slate-500">
                  Confirm your delivery location above to enable order placement.
                </span>
              ) : null}
              <button
                type="submit"
                disabled={creating || restaurantsLoading || !restaurantId || !deliveryLocation.confirmed}
                className="rounded-xl bg-red-600 px-5 py-2.5 text-sm font-semibold text-white shadow-xs transition hover:bg-red-700 disabled:cursor-not-allowed disabled:opacity-50"
              >
                {creating ? 'Placing Order...' : 'Place Order'}
              </button>
            </div>
          </form>
        </section>
      ) : null}

      {/* Recently Accessed Orders */}
      <section className="rounded-2xl border border-slate-200 bg-white shadow-xs">
        <div className="border-b border-slate-200 px-6 py-4">
          <h2 className="text-base font-bold text-slate-900">Recently Accessed Orders</h2>
          <p className="text-xs text-slate-500">
            Session history of real orders queried or tracked in this browser.
          </p>
        </div>

        {recentOrders.length === 0 ? (
          <p className="px-6 py-8 text-center text-xs text-slate-500">
            No orders loaded yet. Use the lookup form above to inspect an order.
          </p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead className="border-b border-slate-200 bg-slate-50 text-[11px] font-semibold uppercase tracking-wide text-slate-500">
                <tr>
                  <th className="px-6 py-3">Order ID</th>
                  <th className="px-4 py-3">Status</th>
                  <th className="px-4 py-3">Payment</th>
                  <th className="px-4 py-3">Amount</th>
                  <th className="px-6 py-3 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {recentOrders.map((order) => (
                  <tr key={order.orderId} className="hover:bg-slate-50/70">
                    <td className="px-6 py-3 font-mono text-xs text-slate-800">{order.orderId}</td>
                    <td className="px-4 py-3">
                      <OrderStatusBadge status={order.status} />
                    </td>
                    <td className="px-4 py-3">
                      {order.paymentStatus ? (
                        <PaymentStatusBadge status={order.paymentStatus} />
                      ) : (
                        <span className="text-xs text-slate-400">—</span>
                      )}
                    </td>
                    <td className="px-4 py-3 text-xs font-medium text-slate-700">
                      {order.totalAmount != null ? `₹${Number(order.totalAmount).toFixed(2)}` : '—'}
                    </td>
                    <td className="px-6 py-3 text-right space-x-2">
                      <button
                        type="button"
                        onClick={() => {
                          setLookupId(order.orderId);
                          fetchOrderById(order.orderId);
                        }}
                        className="rounded-lg border border-slate-200 bg-white px-2.5 py-1 text-xs font-semibold text-slate-700 hover:bg-slate-50"
                      >
                        Inspect
                      </button>
                      {canTrack ? (
                        <Link
                          to={`/orders/${encodeURIComponent(order.orderId)}/track`}
                          className="rounded-lg border border-red-200 bg-red-50 px-2.5 py-1 text-xs font-semibold text-red-700 hover:bg-red-100"
                        >
                          Track
                        </Link>
                      ) : null}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </div>
  );
}
