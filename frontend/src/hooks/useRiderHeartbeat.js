import { useCallback, useEffect, useRef, useState } from 'react';
import { apiClient } from '../api/client.js';

export const HEARTBEAT_INTERVAL_MS = 5000;
export const RIDER_ONLINE_TTL_MS = 60000;

function isValidCoordPair(lat, lng) {
  return (
    Number.isFinite(lat) &&
    Number.isFinite(lng) &&
    lat >= -90 &&
    lat <= 90 &&
    lng >= -180 &&
    lng <= 180
  );
}

function isAbortError(err) {
  return (
    err?.name === 'AbortError' ||
    err?.name === 'CanceledError' ||
    err?.code === 'ERR_CANCELED'
  );
}

function getGeolocationPosition() {
  return new Promise((resolve, reject) => {
    const geo = globalThis.navigator?.geolocation;
    if (!geo || typeof geo.getCurrentPosition !== 'function') {
      const error = new Error('Browser geolocation is unavailable.');
      error.code = 'UNAVAILABLE';
      reject(error);
      return;
    }
    geo.getCurrentPosition(
      (position) => {
        resolve({
          latitude: position.coords.latitude,
          longitude: position.coords.longitude,
        });
      },
      (geoError) => {
        reject(geoError);
      },
      { enableHighAccuracy: true, timeout: 4500, maximumAge: 0 }
    );
  });
}

function formatGeolocationError(err) {
  if (err?.code === 1) {
    return 'Location permission denied. Allow browser location access or switch to manual coordinates.';
  }
  if (err?.code === 2) {
    return 'Current GPS position is unavailable. Check device location services or use manual coordinates.';
  }
  if (err?.code === 3) {
    return 'Timed out while reading GPS position.';
  }
  return err?.message || 'Unable to read browser geolocation.';
}

/**
 * Manages a 5-second automatic rider GPS heartbeat against POST /api/riders/{id}/location.
 * Guarantees no duplicate timers, no overlapping requests, honest backend-only confirmation,
 * and automatic cleanup on stop, sign-out, rider change, or unmount.
 */
export function useRiderHeartbeat({
  riderId,
  enabled,
  mode,
  getManualCoords,
  onSuccess,
}) {
  const [sharingState, setSharingState] = useState('stopped');
  const [isActive, setIsActive] = useState(false);
  const [error, setError] = useState(null);
  const [lastSuccessAt, setLastSuccessAt] = useState(null);
  const [lastConfirmedLocalMs, setLastConfirmedLocalMs] = useState(null);
  const [lastConfirmedCoords, setLastConfirmedCoords] = useState(null);
  const [lastSource, setLastSource] = useState(null);
  const [nowMs, setNowMs] = useState(() => Date.now());

  const activeRef = useRef(false);
  const intervalRef = useRef(null);
  const inFlightRef = useRef(false);
  const abortControllerRef = useRef(null);
  const modeRef = useRef(mode);
  const getManualCoordsRef = useRef(getManualCoords);
  const onSuccessRef = useRef(onSuccess);
  const riderIdRef = useRef(riderId);
  const enabledRef = useRef(enabled);

  useEffect(() => {
    modeRef.current = mode;
  }, [mode]);
  useEffect(() => {
    getManualCoordsRef.current = getManualCoords;
  }, [getManualCoords]);
  useEffect(() => {
    onSuccessRef.current = onSuccess;
  }, [onSuccess]);
  useEffect(() => {
    riderIdRef.current = riderId;
  }, [riderId]);
  useEffect(() => {
    enabledRef.current = enabled;
  }, [enabled]);

  const stop = useCallback((nextError = null) => {
    activeRef.current = false;
    if (intervalRef.current !== null) {
      clearInterval(intervalRef.current);
      intervalRef.current = null;
    }
    if (abortControllerRef.current) {
      abortControllerRef.current.abort();
      abortControllerRef.current = null;
    }
    inFlightRef.current = false;
    setIsActive(false);
    setSharingState(nextError ? 'failed' : 'stopped');
    if (nextError !== null) {
      setError(nextError);
    }
  }, []);

  const sendTick = useCallback(async () => {
    if (!activeRef.current || !enabledRef.current || !riderIdRef.current) {
      return;
    }
    if (inFlightRef.current) {
      // Prevent overlapping geolocation/network calls.
      return;
    }

    inFlightRef.current = true;
    setSharingState('updating');

    const currentMode = modeRef.current;
    let coords;
    try {
      if (currentMode === 'geolocation') {
        coords = await getGeolocationPosition();
      } else {
        const manual = getManualCoordsRef.current?.();
        if (!manual || !isValidCoordPair(manual.latitude, manual.longitude)) {
          throw Object.assign(
            new Error('Enter valid manual latitude (-90 to 90) and longitude (-180 to 180).'),
            { stopSharing: true }
          );
        }
        coords = manual;
      }
    } catch (err) {
      inFlightRef.current = false;
      if (!activeRef.current) {
        return;
      }
      if (err?.code === 1 || err?.code === 'UNAVAILABLE' || err?.stopSharing) {
        stop(formatGeolocationError(err));
      } else {
        setError(formatGeolocationError(err));
        setSharingState('failed');
      }
      return;
    }

    if (!activeRef.current || !enabledRef.current || !riderIdRef.current) {
      inFlightRef.current = false;
      return;
    }

    const controller = new AbortController();
    abortControllerRef.current = controller;

    try {
      const response = await apiClient.post(
        `/api/riders/${encodeURIComponent(riderIdRef.current)}/location`,
        { latitude: coords.latitude, longitude: coords.longitude },
        { signal: controller.signal }
      );
      if (!activeRef.current) {
        return;
      }
      const data = response?.data;
      const receivedLocalMs = Date.now();
      const confirmedTime = data?.lastUpdatedAt ? new Date(data.lastUpdatedAt) : new Date(receivedLocalMs);
      const confirmedMs = Number.isNaN(confirmedTime.getTime()) ? receivedLocalMs : confirmedTime.getTime();
      setLastSuccessAt(new Date(confirmedMs).toISOString());
      setLastConfirmedLocalMs(receivedLocalMs);
      setNowMs(receivedLocalMs);
      setLastConfirmedCoords({
        latitude: typeof data?.latitude === 'number' ? data.latitude : coords.latitude,
        longitude: typeof data?.longitude === 'number' ? data.longitude : coords.longitude,
      });
      setLastSource(currentMode);
      setError(null);
      setSharingState('sharing');
      onSuccessRef.current?.(data);
    } catch (err) {
      if (isAbortError(err) || !activeRef.current) {
        return;
      }
      const status = err?.response?.status;
      const message =
        err?.response?.data?.message ||
        `Location update failed${status ? ` (HTTP ${status})` : ' (network error)'}.`;
      setError(message);
      setSharingState('failed');
    } finally {
      if (abortControllerRef.current === controller) {
        abortControllerRef.current = null;
      }
      inFlightRef.current = false;
    }
  }, [stop]);

  const start = useCallback(() => {
    if (!enabledRef.current || !riderIdRef.current) {
      return;
    }
    if (activeRef.current || intervalRef.current !== null) {
      // Prevent duplicate intervals when Start is clicked repeatedly.
      return;
    }
    setError(null);
    activeRef.current = true;
    setIsActive(true);
    void sendTick();
    intervalRef.current = setInterval(() => {
      void sendTick();
    }, HEARTBEAT_INTERVAL_MS);
  }, [sendTick]);

  const recordManualPingSuccess = useCallback((data) => {
    const receivedLocalMs = Date.now();
    const confirmedTime = data?.lastUpdatedAt ? new Date(data.lastUpdatedAt) : new Date(receivedLocalMs);
    const confirmedMs = Number.isNaN(confirmedTime.getTime()) ? receivedLocalMs : confirmedTime.getTime();
    setLastSuccessAt(new Date(confirmedMs).toISOString());
    setLastConfirmedLocalMs(receivedLocalMs);
    setNowMs(receivedLocalMs);
    setLastConfirmedCoords({
      latitude: data.latitude,
      longitude: data.longitude,
    });
    setLastSource('manual');
    setError(null);
  }, []);

  // Stop immediately on sign-out or authenticated rider change, and clear stale confirmation state.
  useEffect(() => {
    return () => {
      stop(null);
    };
  }, [enabled, riderId, stop]);

  useEffect(() => {
    setLastSuccessAt(null);
    setLastConfirmedLocalMs(null);
    setLastConfirmedCoords(null);
    setLastSource(null);
    setError(null);
  }, [riderId, enabled]);

  // Periodically evaluate TTL expiry using local receipt time so clock skew never misreports Online/Offline.
  useEffect(() => {
    if (lastConfirmedLocalMs === null) {
      return undefined;
    }
    const timer = setInterval(() => {
      setNowMs(Date.now());
    }, HEARTBEAT_INTERVAL_MS);
    return () => clearInterval(timer);
  }, [lastConfirmedLocalMs]);

  const isConfirmedOnline =
    lastConfirmedLocalMs !== null && nowMs - lastConfirmedLocalMs <= RIDER_ONLINE_TTL_MS;

  return {
    sharingState,
    isActive,
    error,
    lastSuccessAt,
    lastConfirmedCoords,
    lastSource,
    isConfirmedOnline,
    start,
    stop: () => stop(null),
    recordManualPingSuccess,
  };
}
