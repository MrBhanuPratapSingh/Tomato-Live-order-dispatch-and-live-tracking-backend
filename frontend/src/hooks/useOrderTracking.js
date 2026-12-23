import { useCallback, useEffect, useRef, useState } from 'react';
import { TERMINAL_ORDER_STATUSES, connectOrderTracking } from '../api/tracking.js';

function isOlderGpsUpdate(currentSnapshot, incomingSnapshot) {
  if (!currentSnapshot?.riderOnline || !currentSnapshot?.riderLocation?.lastUpdatedAt) {
    return false;
  }
  const incomingTs = Date.parse(incomingSnapshot?.riderLocation?.lastUpdatedAt);
  const currentTs = Date.parse(currentSnapshot.riderLocation.lastUpdatedAt);
  if (!Number.isFinite(incomingTs) || !Number.isFinite(currentTs)) {
    return false;
  }
  return incomingTs < currentTs;
}

/**
 * React hook managing the authenticated SSE live-tracking lifecycle for one order.
 */
export function useOrderTracking(
  orderId,
  token,
  { onUnauthorized, fetchImpl, maxRetries, initialBackoffMs, maxBackoffMs } = {}
) {
  const [snapshot, setSnapshot] = useState(null);
  const [connectionState, setConnectionState] = useState('idle');
  const [error, setError] = useState(null);
  const [lastEventName, setLastEventName] = useState(null);
  const [connectNonce, setConnectNonce] = useState(0);

  const onUnauthorizedRef = useRef(onUnauthorized);
  useEffect(() => {
    onUnauthorizedRef.current = onUnauthorized;
  }, [onUnauthorized]);

  const reconnect = useCallback(() => {
    setError(null);
    setConnectNonce((n) => n + 1);
  }, []);

  useEffect(() => {
    if (!orderId || !token) {
      setSnapshot(null);
      setError(null);
      setLastEventName(null);
      setConnectionState('idle');
      return undefined;
    }

    setError(null);
    setConnectionState('connecting');

    const connection = connectOrderTracking({
      orderId,
      token,
      fetchImpl,
      maxRetries,
      initialBackoffMs,
      maxBackoffMs,
      onStateChange: (nextState) => {
        setConnectionState(nextState);
      },
      onError: (nextError) => {
        setError(nextError);
      },
      onUnauthorized: (message) => {
        onUnauthorizedRef.current?.(message);
      },
      onEvent: ({ event, data }) => {
        setError(null);
        setLastEventName(event);
        setSnapshot((current) => {
          if (!data || typeof data !== 'object') {
            return current;
          }
          if (event === 'snapshot') {
            return data;
          }
          if (current && TERMINAL_ORDER_STATUSES.has(current.status)) {
            return current;
          }
          if (event === 'rider-location' && isOlderGpsUpdate(current, data)) {
            return current;
          }
          return data;
        });
      },
    });

    return () => {
      connection.abort();
    };
  }, [orderId, token, connectNonce, fetchImpl, maxRetries, initialBackoffMs, maxBackoffMs]);

  return {
    snapshot,
    connectionState,
    error,
    lastEventName,
    reconnect,
  };
}
