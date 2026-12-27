import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import 'leaflet/dist/leaflet.css';
import {
  Circle,
  CircleMarker,
  MapContainer,
  Marker,
  Popup,
  TileLayer,
  useMap,
  useMapEvents,
} from 'react-leaflet';
import {
  BROAD_AREA_MAP_ZOOM,
  LOCALITY_MAP_ZOOM,
  STREET_MAP_ZOOM,
  formatCoordinates,
  getMatchLabel,
  getMatchPrecision,
  getPrecisionZoom,
  getReverseMatchLabel,
  isApproximateLocation,
  parseAddressBreakdown,
  resolvePreferredAddress,
  reverseGeocode,
  searchAddresses,
} from '../utils/geocoding.js';
import {
  LABELS_ATTRIBUTION,
  LABELS_MAX_NATIVE_ZOOM,
  OSM_MAX_ZOOM,
  OSM_TILE_ATTRIBUTION,
  OSM_TILE_URL,
  PLACES_LABELS_URL,
  SATELLITE_LABELS_URL,
  SATELLITE_MAX_ZOOM,
  SATELLITE_TILE_ATTRIBUTION,
  SATELLITE_TILE_URL,
  createDeliveryPinIcon,
  isValidCoordinates,
} from '../utils/mapUtils.js';
import {
  AlertIcon,
  CheckCircleIcon,
  LocateIcon,
  SearchIcon,
  TrackingIcon,
} from './Icons.jsx';

// Neutral viewport center used strictly before the customer selects a pin (no marker placed).
const INITIAL_MAP_CENTER = [20.5937, 78.9629];
const INITIAL_MAP_ZOOM = 5;
const MIN_STREET_VISIBLE_ZOOM = 17;
const GPS_MAP_ZOOM = LOCALITY_MAP_ZOOM;
const GPS_LOW_ACCURACY_ZOOM = BROAD_AREA_MAP_ZOOM;
const LOW_GPS_ACCURACY_METERS = 100;

function getPrecisionBadgeClasses(result, forceApproximate = false) {
  if (forceApproximate) {
    return 'border-amber-200 bg-amber-50 text-amber-800';
  }
  const precision = getMatchPrecision(result);
  if (precision === 'building') {
    return 'border-emerald-200 bg-emerald-50 text-emerald-700';
  }
  if (precision === 'street') {
    return 'border-sky-200 bg-sky-50 text-sky-700';
  }
  return 'border-amber-200 bg-amber-50 text-amber-800';
}

function MatchPrecisionBadge({ result, useReverseLabel = false, forceApproximate = false }) {
  if (!result) {
    return null;
  }
  const label = forceApproximate
    ? 'Approximate Location'
    : useReverseLabel
      ? getReverseMatchLabel(result)
      : getMatchLabel(result);
  return (
    <span
      className={`inline-flex shrink-0 items-center rounded-full border px-2 py-0.5 text-[10px] font-semibold ${getPrecisionBadgeClasses(result, forceApproximate)}`}
    >
      {label}
    </span>
  );
}

function AddressHierarchySummary({ addressText, result }) {
  const breakdown = parseAddressBreakdown(addressText, result);
  if (!breakdown) {
    return null;
  }
  const fields = [
    ['House', breakdown.house],
    ['Block', breakdown.block],
    ['Sector', breakdown.sector],
    ['Street', breakdown.street],
    ['Locality', breakdown.locality],
    ['City', breakdown.city],
    ['District', breakdown.district],
    ['State', breakdown.state],
    ['Postcode', breakdown.postcode],
  ].filter(([, value]) => Boolean(value));

  if (fields.length === 0) {
    return null;
  }

  return (
    <dl
      aria-label="Resolved address details"
      className="mt-1.5 flex flex-wrap gap-1.5 text-[10px] text-slate-600"
    >
      {fields.map(([label, val]) => (
        <div
          key={label}
          className="inline-flex items-center gap-1 rounded-md border border-slate-200 bg-white px-2 py-0.5"
        >
          <dt className="font-semibold text-slate-500">{label}:</dt>
          <dd className="text-slate-800">{val}</dd>
        </div>
      ))}
    </dl>
  );
}

function getGpsAccuracyTier(accuracyMeters) {
  if (accuracyMeters == null) {
    return { label: 'Accuracy unknown', classes: 'border-slate-200 bg-slate-50 text-slate-600' };
  }
  if (accuracyMeters <= 50) {
    return {
      label: `GPS ±${accuracyMeters} m`,
      classes: 'border-emerald-200 bg-emerald-50 text-emerald-700',
    };
  }
  if (accuracyMeters <= LOW_GPS_ACCURACY_METERS) {
    return {
      label: `GPS ±${accuracyMeters} m · Moderate`,
      classes: 'border-sky-200 bg-sky-50 text-sky-700',
    };
  }
  return {
    label: `GPS ±${accuracyMeters} m · Not house-level`,
    classes: 'border-amber-200 bg-amber-50 text-amber-800',
  };
}

export const EMPTY_DELIVERY_LOCATION = {
  address: '',
  latitude: null,
  longitude: null,
  confirmed: false,
  source: null,
};

function logGpsDiagnostic(event, detail) {
  if (import.meta.env.DEV) {
    console.info(`[TomatoLive GPS] ${event}`, detail ?? '');
  }
}

function getGeolocationErrorMessage(error) {
  switch (error?.code) {
    case 1:
      return 'GPS permission denied. To enable location access, click the site settings (lock/tune) icon in your browser address bar, set Location to Allow, and click Retry Location.';
    case 2:
      return 'GPS unavailable right now. Check your device location settings, retry, search for an address, or click on the map.';
    case 3:
      return 'GPS request timed out. Please move to an area with better signal and retry, search for an address, or click on the map.';
    default:
      return 'GPS unavailable. Unable to get your current location — please retry, search for an address, or click on the map.';
  }
}

function getGpsStatusFromError(error) {
  if (error?.code === 1) {
    return 'GPS permission denied';
  }
  return 'GPS unavailable';
}

function isAbortError(err) {
  return err?.name === 'AbortError';
}

function MapEventHandler({ interactive, onSelectPoint, onZoomChange }) {
  useMapEvents({
    click(event) {
      if (!interactive) {
        return;
      }
      const { lat, lng } = event.latlng;
      if (isValidCoordinates(lat, lng)) {
        onSelectPoint(lat, lng);
      }
    },
    zoomend(event) {
      const nextZoom = event?.target?.getZoom?.();
      if (typeof nextZoom === 'number' && Number.isFinite(nextZoom)) {
        onZoomChange?.(nextZoom);
      }
    },
  });
  return null;
}

function MapViewController({ focusRequest }) {
  const map = useMap();

  useEffect(() => {
    if (!map || !focusRequest || !isValidCoordinates(focusRequest.latitude, focusRequest.longitude)) {
      return;
    }
    const target = [focusRequest.latitude, focusRequest.longitude];
    if (focusRequest.mode === 'zoom') {
      const requestedZoom = Math.min(focusRequest.zoom ?? STREET_MAP_ZOOM, OSM_MAX_ZOOM);
      const currentZoom = typeof map.getZoom === 'function' ? map.getZoom() : INITIAL_MAP_ZOOM;
      // Avoid slow/aborted tile jumps when leaping from country overview directly to street level.
      const animate = Math.abs(requestedZoom - currentZoom) <= 3;
      map.setView(target, requestedZoom, { animate });
      return;
    }
    if (typeof map.panTo === 'function') {
      map.panTo(target, { animate: true });
    } else {
      const currentZoom = typeof map.getZoom === 'function' ? map.getZoom() : STREET_MAP_ZOOM;
      map.setView(target, currentZoom, { animate: true });
    }
  }, [map, focusRequest]);

  return null;
}

export default function DeliveryLocationPicker({
  value = EMPTY_DELIVERY_LOCATION,
  onChange,
  disabled = false,
  resetKey = null,
}) {
  const [searchQuery, setSearchQuery] = useState('');
  const [suggestions, setSuggestions] = useState([]);
  const [hasSearched, setHasSearched] = useState(false);
  const [searching, setSearching] = useState(false);
  const [locating, setLocating] = useState(false);
  const [reverseGeocoding, setReverseGeocoding] = useState(false);
  const [searchError, setSearchError] = useState(null);
  const [geoError, setGeoError] = useState(null);
  const [reverseNote, setReverseNote] = useState(null);
  const [addressVerificationWarning, setAddressVerificationWarning] = useState(null);
  const [selectedMatchMeta, setSelectedMatchMeta] = useState(null);
  const [fallbackNotice, setFallbackNotice] = useState(null);
  const [mapZoom, setMapZoom] = useState(INITIAL_MAP_ZOOM);
  const [mapFocusRequest, setMapFocusRequest] = useState(null);
  const [mapLayer, setMapLayer] = useState('street');
  const [showLabels, setShowLabels] = useState(true);
  const [tileError, setTileError] = useState(false);
  // Three strictly separated location states:
  // 1) gpsLocation: raw device GPS fix + accuracy radius (never mutated by pin drags or searches)
  // 2) selectedMatchMeta: geocoded provider response (never claimed exact when approximate/fallback)
  // 3) value: customer's selected / confirmed delivery entrance pin + address
  const [gpsLocation, setGpsLocation] = useState(null);
  const [gpsAccuracy, setGpsAccuracy] = useState(null);
  const [gpsStatus, setGpsStatus] = useState(null);
  const [entranceVerified, setEntranceVerified] = useState(false);

  const epochRef = useRef(0);
  const searchAbortRef = useRef(null);
  const reverseAbortRef = useRef(null);
  const focusSeqRef = useRef(0);
  const latestValueRef = useRef(value);
  const addressEditedRef = useRef(false);

  latestValueRef.current = value;

  const hasCoordinates = isValidCoordinates(value?.latitude, value?.longitude);
  const isConfirmed = Boolean(value?.confirmed) && hasCoordinates;
  const mapInteractive = !disabled && !isConfirmed;

  const deliveryPinIcon = useMemo(
    () =>
      createDeliveryPinIcon({
        bgColor: isConfirmed ? '#059669' : '#dc2626',
        borderColor: '#ffffff',
      }),
    [isConfirmed]
  );

  const queueMapFocus = useCallback((latitude, longitude, { mode = 'pan', zoom } = {}) => {
    if (!isValidCoordinates(latitude, longitude)) {
      return;
    }
    focusSeqRef.current += 1;
    setMapFocusRequest({
      latitude,
      longitude,
      mode,
      zoom,
      seq: focusSeqRef.current,
    });
    if (mode === 'zoom' && typeof zoom === 'number' && Number.isFinite(zoom)) {
      setMapZoom(Math.min(zoom, OSM_MAX_ZOOM));
    }
  }, []);

  const cancelPending = useCallback(() => {
    epochRef.current += 1;
    if (searchAbortRef.current) {
      searchAbortRef.current.abort();
      searchAbortRef.current = null;
    }
    if (reverseAbortRef.current) {
      reverseAbortRef.current.abort();
      reverseAbortRef.current = null;
    }
  }, []);

  useEffect(() => {
    cancelPending();
    setSearchQuery('');
    setSuggestions([]);
    setHasSearched(false);
    setSearching(false);
    setLocating(false);
    setReverseGeocoding(false);
    setSearchError(null);
    setGeoError(null);
    setReverseNote(null);
    setAddressVerificationWarning(null);
    setSelectedMatchMeta(null);
    setFallbackNotice(null);
    setMapZoom(INITIAL_MAP_ZOOM);
    setMapFocusRequest(null);
    setTileError(false);
    setGpsLocation(null);
    setGpsAccuracy(null);
    setGpsStatus(null);
    setEntranceVerified(false);
    addressEditedRef.current = false;

    return () => {
      cancelPending();
    };
  }, [resetKey, cancelPending]);

  const emitChange = useCallback(
    (patch) => {
      const next = {
        ...EMPTY_DELIVERY_LOCATION,
        ...latestValueRef.current,
        ...patch,
      };
      latestValueRef.current = next;
      onChange?.(next);
    },
    [onChange]
  );

  const runReverseGeocode = useCallback(
    async (latitude, longitude, epoch, { preserveManualAddress = false, source = 'map' } = {}) => {
      if (reverseAbortRef.current) {
        reverseAbortRef.current.abort();
      }
      const controller = new AbortController();
      reverseAbortRef.current = controller;

      const locationChangeLabel = source === 'gps' ? 'current GPS location' : 'new pin location';

      setReverseGeocoding(true);
      setReverseNote(null);
      if (preserveManualAddress) {
        setAddressVerificationWarning(
          `Moved to ${locationChangeLabel}. Your manually entered address was kept — please verify it matches this location.`
        );
      } else {
        setAddressVerificationWarning(null);
      }

      try {
        logGpsDiagnostic('reverse-geocode request', { latitude, longitude, source });
        const result = await reverseGeocode(latitude, longitude, {
          signal: controller.signal,
        });
        logGpsDiagnostic('reverse-geocode response', result);
        if (epochRef.current !== epoch || controller.signal.aborted) {
          return;
        }
        if (result?.displayName) {
          setSelectedMatchMeta(result);
          if (preserveManualAddress || addressEditedRef.current) {
            setAddressVerificationWarning(
              `Moved to ${locationChangeLabel}. Your manually entered address was kept — please verify it matches this location. (Map reports: ${result.displayName})`
            );
          } else {
            emitChange({ address: result.displayName });
          }
        } else if (preserveManualAddress || addressEditedRef.current) {
          setAddressVerificationWarning(
            `Moved to ${locationChangeLabel}. Your manually entered address was kept — please verify it matches this location.`
          );
        } else {
          setReverseNote(
            'Could not resolve a street address for these coordinates. Coordinates are saved — please enter your delivery address below.'
          );
        }
      } catch (err) {
        if (isAbortError(err) || epochRef.current !== epoch) {
          return;
        }
        const detail =
          err instanceof Error && err.message
            ? err.message
            : 'Could not look up the street address automatically.';
        if (preserveManualAddress || addressEditedRef.current) {
          setAddressVerificationWarning(
            `Moved to ${locationChangeLabel}. Your manually entered address was kept — please verify it matches this location. (${detail})`
          );
        } else {
          setReverseNote(`${detail} Coordinates are saved — please enter your delivery address below.`);
        }
      } finally {
        if (reverseAbortRef.current === controller) {
          reverseAbortRef.current = null;
        }
        if (epochRef.current === epoch) {
          setReverseGeocoding(false);
        }
      }
    },
    [emitChange]
  );

  const selectPoint = useCallback(
    (latitude, longitude, source, { accuracy = null } = {}) => {
      if (!isValidCoordinates(latitude, longitude)) {
        return;
      }
      const roundedLat = Number(latitude.toFixed(6));
      const roundedLng = Number(longitude.toFixed(6));
      const manualAddress = latestValueRef.current?.address?.trim() || '';
      const preserveManualAddress = addressEditedRef.current && manualAddress.length > 0;

      setEntranceVerified(false);
      if (source !== 'gps') {
        setGpsStatus(null);
      }
      setSuggestions([]);
      setHasSearched(false);
      setFallbackNotice(null);
      setSelectedMatchMeta(null);
      setSearchError(null);
      setReverseNote(null);

      // Preserve only manually entered address text (with explicit verification warning).
      // Never silently retain an old searched or previously geocoded address for a new pin/GPS point.
      if (!preserveManualAddress) {
        addressEditedRef.current = false;
      }

      emitChange({
        address: preserveManualAddress ? latestValueRef.current.address : '',
        latitude: roundedLat,
        longitude: roundedLng,
        confirmed: false,
        source,
      });

      if (source === 'gps') {
        const gpsZoom =
          accuracy != null && accuracy > LOW_GPS_ACCURACY_METERS
            ? GPS_LOW_ACCURACY_ZOOM
            : GPS_MAP_ZOOM;
        queueMapFocus(roundedLat, roundedLng, { mode: 'zoom', zoom: gpsZoom });
      } else {
        queueMapFocus(roundedLat, roundedLng, { mode: 'pan' });
      }

      const currentEpoch = epochRef.current;
      runReverseGeocode(roundedLat, roundedLng, currentEpoch, {
        preserveManualAddress,
        source,
      });
    },
    [emitChange, queueMapFocus, runReverseGeocode]
  );

  const handleUseCurrentLocation = () => {
    if (disabled || isConfirmed) {
      return;
    }

    // Cancel any older search or reverse-geocode request so stale results cannot overwrite GPS.
    epochRef.current += 1;
    if (searchAbortRef.current) {
      searchAbortRef.current.abort();
      searchAbortRef.current = null;
      setSearching(false);
    }
    if (reverseAbortRef.current) {
      reverseAbortRef.current.abort();
      reverseAbortRef.current = null;
      setReverseGeocoding(false);
    }

    setGeoError(null);
    setSearchError(null);
    setSuggestions([]);
    setHasSearched(false);
    setFallbackNotice(null);

    const hasGeolocation = typeof navigator !== 'undefined' && Boolean(navigator.geolocation);
    logGpsDiagnostic('Use My Current Location clicked', { hasGeolocation });

    if (!hasGeolocation) {
      setGpsStatus('GPS unavailable');
      setGeoError(
        'GPS unavailable: Geolocation is not supported by your browser. Please search for an address or click on the map.'
      );
      return;
    }

    if (typeof navigator.permissions?.query === 'function') {
      navigator.permissions
        .query({ name: 'geolocation' })
        .then((perm) => {
          logGpsDiagnostic('permission state', { state: perm.state });
        })
        .catch(() => {
          logGpsDiagnostic('permission state', { state: 'unknown' });
        });
    }

    const requestEpoch = epochRef.current;
    setLocating(true);
    setGpsStatus('Detecting GPS...');

    navigator.geolocation.getCurrentPosition(
      (position) => {
        if (epochRef.current !== requestEpoch) {
          return;
        }
        setLocating(false);
        const lat = position?.coords?.latitude;
        const lng = position?.coords?.longitude;
        const rawAccuracy = position?.coords?.accuracy;
        logGpsDiagnostic('raw position received', {
          latitude: lat,
          longitude: lng,
          accuracyMeters: rawAccuracy,
        });
        if (!isValidCoordinates(lat, lng)) {
          setGpsStatus('GPS unavailable');
          setGeoError(
            'Received invalid coordinates from your browser. Please retry, search for an address, or click on the map.'
          );
          return;
        }
        const nextAccuracy =
          typeof rawAccuracy === 'number' && Number.isFinite(rawAccuracy) && rawAccuracy >= 0
            ? Math.round(rawAccuracy)
            : null;
        setGpsLocation({
          latitude: Number(lat.toFixed(6)),
          longitude: Number(lng.toFixed(6)),
          accuracyMeters: nextAccuracy,
          capturedAt: new Date().toISOString(),
        });
        setGpsAccuracy(nextAccuracy);
        setGpsStatus(
          nextAccuracy != null ? `GPS detected ±${nextAccuracy} metres` : 'GPS detected'
        );
        selectPoint(lat, lng, 'gps', { accuracy: nextAccuracy });
      },
      (error) => {
        if (epochRef.current !== requestEpoch) {
          return;
        }
        logGpsDiagnostic('geolocation error', { code: error?.code, message: error?.message });
        setLocating(false);
        setGpsStatus(getGpsStatusFromError(error));
        setGeoError(getGeolocationErrorMessage(error));
      },
      {
        enableHighAccuracy: true,
        timeout: 10000,
        maximumAge: 0,
      }
    );
  };

  const handleSearch = async () => {
    if (disabled || isConfirmed) {
      return;
    }
    const trimmed = searchQuery.trim();
    setSearchError(null);
    setGeoError(null);

    if (trimmed.length < 3) {
      setSuggestions([]);
      setHasSearched(false);
      setSearchError('Enter at least 3 characters (address, locality, landmark, or pincode).');
      return;
    }

    if (searchAbortRef.current) {
      searchAbortRef.current.abort();
    }
    const controller = new AbortController();
    searchAbortRef.current = controller;
    const requestEpoch = epochRef.current;

    setSearching(true);
    setHasSearched(false);
    setFallbackNotice(null);

    try {
      const results = await searchAddresses(trimmed, { signal: controller.signal });
      if (epochRef.current !== requestEpoch || controller.signal.aborted) {
        return;
      }
      setSuggestions(results);
      setHasSearched(true);
      const firstFallback = results.find((item) => item?.isFallback);
      if (firstFallback) {
        setFallbackNotice(
          `No exact house/block match found. Showing nearest verified results for "${firstFallback.fallbackQuery}" — select one, zoom in, and drag the pin to your exact building.`
        );
      }
    } catch (err) {
      if (isAbortError(err) || epochRef.current !== requestEpoch) {
        return;
      }
      setEntranceVerified(false);
      if (source !== 'gps') {
        setGpsStatus(null);
      }
      setSuggestions([]);
      setHasSearched(false);
      setFallbackNotice(null);
      setSearchError(
        err instanceof Error
          ? err.message
          : 'Unable to search addresses right now. Please click on the map instead.'
      );
    } finally {
      if (searchAbortRef.current === controller) {
        searchAbortRef.current = null;
      }
      if (epochRef.current === requestEpoch) {
        setSearching(false);
      }
    }
  };

  const handleSearchKeyDown = (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      handleSearch();
    }
  };

  const handleSelectSuggestion = (suggestion) => {
    if (disabled || isConfirmed) {
      return;
    }
    if (reverseAbortRef.current) {
      reverseAbortRef.current.abort();
      reverseAbortRef.current = null;
    }
    const preferred = resolvePreferredAddress(searchQuery, suggestion.displayName);
    const trimmedQuery = typeof searchQuery === 'string' ? searchQuery.trim().slice(0, 500) : '';
    const isFallbackResult = Boolean(suggestion.isFallback);
    // For fallback results (nearest road/locality), always preserve the customer's full typed address.
    const resolvedAddress = isFallbackResult && trimmedQuery ? trimmedQuery : preferred.address;
    const preservedUserAddress =
      (isFallbackResult && Boolean(trimmedQuery)) || preferred.preservedUserAddress;
    const latNum = Number(suggestion.latitude.toFixed(6));
    const lngNum = Number(suggestion.longitude.toFixed(6));
    const targetZoom = isFallbackResult ? LOCALITY_MAP_ZOOM : getPrecisionZoom(suggestion);
    const approximate = isFallbackResult || isApproximateLocation(suggestion);

    setReverseGeocoding(false);
    setAddressVerificationWarning(null);
    setSelectedMatchMeta(suggestion);
    setFallbackNotice(null);
    setEntranceVerified(false);
    setGpsStatus(null);

    if (isFallbackResult && preservedUserAddress) {
      setReverseNote(
        `Approximate Location — exact house/block was not found in OpenStreetMap. Map centered on nearest verified location (${suggestion.displayName}) while keeping your full Delivery Address. Switch to Satellite view or use the area labels to drag the pin onto your exact building.`
      );
    } else if (preservedUserAddress && approximate) {
      setReverseNote(
        'Approximate Location — kept your full searched address. Zoom in or switch to Satellite view and drag the pin to your exact building.'
      );
    } else if (preservedUserAddress) {
      setReverseNote(
        'Kept your full searched address because the map result was less specific. You can edit it below if needed.'
      );
    } else if (approximate) {
      setReverseNote(
        'Approximate Location — zoom in or switch to Satellite view and drag the pin to your exact building.'
      );
    } else {
      setReverseNote(null);
    }

    setGeoError(null);
    setSearchError(null);
    setSuggestions([]);
    setHasSearched(false);
    if (!preservedUserAddress) {
      setSearchQuery(suggestion.displayName);
    }
    addressEditedRef.current = false;

    emitChange({
      address: resolvedAddress,
      latitude: latNum,
      longitude: lngNum,
      confirmed: false,
      source: 'search',
    });

    queueMapFocus(latNum, lngNum, { mode: 'zoom', zoom: targetZoom });
  };

  const handleRecenterPin = () => {
    if (!hasCoordinates) {
      return;
    }
    const preferredZoom = selectedMatchMeta ? getPrecisionZoom(selectedMatchMeta) : STREET_MAP_ZOOM;
    queueMapFocus(value.latitude, value.longitude, {
      mode: 'zoom',
      zoom: Math.max(mapZoom, preferredZoom),
    });
  };

  const handleMapClick = useCallback(
    (lat, lng) => {
      if (!mapInteractive) {
        return;
      }
      setGeoError(null);
      selectPoint(lat, lng, 'map');
    },
    [mapInteractive, selectPoint]
  );

  const handleMarkerDragEnd = useCallback(
    (event) => {
      if (!mapInteractive) {
        return;
      }
      const marker = event?.target;
      const pos = marker?.getLatLng?.();
      if (pos && isValidCoordinates(pos.lat, pos.lng)) {
        setGeoError(null);
        selectPoint(pos.lat, pos.lng, 'map');
      }
    },
    [mapInteractive, selectPoint]
  );

  const handleAddressChange = (e) => {
    addressEditedRef.current = true;
    setEntranceVerified(false);
    emitChange({
      address: e.target.value,
      confirmed: false,
    });
  };

  const handleConfirmLocation = () => {
    if (disabled || !hasCoordinates || !value.address.trim() || !entranceVerified) {
      return;
    }
    setSuggestions([]);
    setHasSearched(false);
    setSearchError(null);
    setGeoError(null);
    setAddressVerificationWarning(null);
    emitChange({
      address: value.address.trim(),
      confirmed: true,
    });
  };

  const handleChangeLocation = () => {
    if (disabled) {
      return;
    }
    setEntranceVerified(false);
    emitChange({ confirmed: false });
  };

  const canConfirm =
    !disabled && !isConfirmed && hasCoordinates && value.address.trim().length > 0 && entranceVerified;
  const formattedCoords = hasCoordinates
    ? formatCoordinates(value.latitude, value.longitude)
    : null;
  const hasGpsLocation = Boolean(
    gpsLocation && isValidCoordinates(gpsLocation.latitude, gpsLocation.longitude)
  );
  const formattedGpsCoords = hasGpsLocation
    ? formatCoordinates(gpsLocation.latitude, gpsLocation.longitude)
    : null;
  const pinAdjustedFromGps =
    hasGpsLocation &&
    hasCoordinates &&
    (Math.abs(value.latitude - gpsLocation.latitude) > 0.00001 ||
      Math.abs(value.longitude - gpsLocation.longitude) > 0.00001);
  const hasApproximateSource =
    Boolean(selectedMatchMeta?.isFallback) ||
    (selectedMatchMeta && isApproximateLocation(selectedMatchMeta)) ||
    (value?.source === 'gps' &&
      gpsLocation?.accuracyMeters != null &&
      gpsLocation.accuracyMeters > LOW_GPS_ACCURACY_METERS);
  const gpsTier = getGpsAccuracyTier(gpsLocation?.accuracyMeters ?? gpsAccuracy);

  return (
    <div className="space-y-4 rounded-2xl border border-slate-200 bg-slate-50/70 p-4 sm:p-5">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div>
          <h3 className="flex items-center gap-1.5 text-sm font-bold text-slate-900">
            <TrackingIcon className="h-4 w-4 text-red-600" />
            Delivery Location
          </h3>
          <p className="mt-0.5 text-xs text-slate-500">
            Use your current location, search an address, or click the map and drag the pin.
          </p>
        </div>
        {isConfirmed ? (
          <span className="inline-flex items-center gap-1 rounded-full border border-emerald-200 bg-emerald-50 px-2.5 py-1 text-[11px] font-semibold text-emerald-700">
            <CheckCircleIcon className="h-3.5 w-3.5" />
            Confirmed
          </span>
        ) : (
          <span className="inline-flex items-center rounded-full border border-amber-200 bg-amber-50 px-2.5 py-1 text-[11px] font-semibold text-amber-700">
            Confirmation required
          </span>
        )}
      </div>

      {/* Search + Current Location Controls */}
      <div className="flex flex-col gap-2.5 sm:flex-row sm:items-end">
        <div className="flex-1">
          <label
            htmlFor="delivery-address-search"
            className="block text-xs font-semibold text-slate-700"
          >
            Search Delivery Address
          </label>
          <div className="mt-1 flex gap-2">
            <input
              id="delivery-address-search"
              type="text"
              value={searchQuery}
              onChange={(e) => {
                setSearchQuery(e.target.value);
                if (searchError) {
                  setSearchError(null);
                }
              }}
              onKeyDown={handleSearchKeyDown}
              disabled={disabled || isConfirmed}
              placeholder="Street, locality, landmark, or pincode"
              className="min-w-0 flex-1 rounded-xl border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 placeholder-slate-400 focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100 disabled:bg-slate-100 disabled:text-slate-500"
            />
            <button
              type="button"
              onClick={handleSearch}
              disabled={disabled || isConfirmed || searching}
              className="inline-flex shrink-0 items-center gap-1.5 rounded-xl border border-slate-300 bg-white px-3.5 py-2 text-xs font-semibold text-slate-800 shadow-xs transition hover:border-red-300 hover:bg-red-50 hover:text-red-700 disabled:cursor-not-allowed disabled:opacity-50"
            >
              <SearchIcon className="h-3.5 w-3.5" />
              {searching ? 'Searching...' : 'Search'}
            </button>
          </div>
        </div>

        <button
          type="button"
          onClick={handleUseCurrentLocation}
          disabled={disabled || isConfirmed || locating}
          className="inline-flex shrink-0 items-center justify-center gap-1.5 rounded-xl border border-red-200 bg-red-50 px-3.5 py-2 text-xs font-semibold text-red-700 shadow-xs transition hover:bg-red-100 disabled:cursor-not-allowed disabled:opacity-50 sm:mb-0"
        >
          {locating ? (
            <span
              aria-hidden="true"
              className="h-3.5 w-3.5 animate-spin rounded-full border-2 border-red-300 border-t-red-700"
            />
          ) : (
            <LocateIcon className="h-4 w-4" />
          )}
          {locating ? 'Detecting location...' : 'Use My Current Location'}
        </button>
      </div>

      {/* Visible GPS status */}
      {gpsStatus ? (
        <div
          role="status"
          data-testid="gps-status"
          className={`flex items-center gap-2 rounded-xl border px-3 py-1.5 text-xs font-medium ${
            gpsStatus.startsWith('GPS permission denied') || gpsStatus.startsWith('GPS unavailable')
              ? 'border-red-200 bg-red-50 text-red-700'
              : gpsStatus.startsWith('Detecting')
                ? 'border-slate-200 bg-white text-slate-700'
                : 'border-emerald-200 bg-emerald-50 text-emerald-800'
          }`}
        >
          {locating ? (
            <span
              aria-hidden="true"
              className="h-3 w-3 animate-spin rounded-full border-2 border-slate-300 border-t-red-600"
            />
          ) : null}
          <span>{gpsStatus}</span>
        </div>
      ) : null}

      {/* Inline errors */}
      {geoError ? (
        <div
          role="alert"
          className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-red-200 bg-red-50 px-3 py-2 text-xs text-red-700"
        >
          <span className="flex min-w-0 flex-1 items-start gap-2">
            <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
            <span>{geoError}</span>
          </span>
          <button
            type="button"
            onClick={handleUseCurrentLocation}
            disabled={disabled || isConfirmed || locating}
            className="shrink-0 rounded-lg border border-red-300 bg-white px-2.5 py-1 text-[11px] font-semibold text-red-700 transition hover:bg-red-100 disabled:opacity-50"
          >
            Retry Location
          </button>
        </div>
      ) : null}

      {searchError ? (
        <div
          role="alert"
          className="flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-3 py-2 text-xs text-red-700"
        >
          <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
          <span>{searchError}</span>
        </div>
      ) : null}

      {/* Search suggestions */}
      {fallbackNotice && suggestions.length > 0 ? (
        <div
          role="status"
          className="flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-800"
        >
          <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />
          <span>{fallbackNotice}</span>
        </div>
      ) : null}

      {suggestions.length > 0 ? (
        <div
          role="listbox"
          aria-label="Address suggestions"
          className="divide-y divide-slate-100 overflow-hidden rounded-xl border border-slate-200 bg-white shadow-xs"
        >
          {suggestions.map((item) => (
            <button
              key={item.id}
              type="button"
              role="option"
              aria-selected="false"
              onClick={() => handleSelectSuggestion(item)}
              className="flex w-full items-start justify-between gap-2.5 px-3.5 py-2.5 text-left text-xs transition hover:bg-red-50"
            >
              <span className="flex min-w-0 flex-1 items-start gap-2.5">
                <TrackingIcon className="mt-0.5 h-3.5 w-3.5 shrink-0 text-red-500" />
                <span className="min-w-0 flex-1 text-slate-800">{item.displayName}</span>
              </span>
              <MatchPrecisionBadge result={item} forceApproximate={Boolean(item?.isFallback)} />
            </button>
          ))}
        </div>
      ) : hasSearched && !searching && !searchError ? (
        <p className="rounded-xl border border-slate-200 bg-white px-3.5 py-2.5 text-xs text-slate-600">
          No matching locations found. Try a broader search or click directly on the map.
        </p>
      ) : null}

      {/* Interactive Leaflet Map */}
      <div className="overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-xs">
        <div className={`relative h-72 w-full sm:h-96 ${mapInteractive ? 'cursor-crosshair' : ''}`}>
          <div className="absolute right-3 top-3 z-[11] flex flex-wrap items-center justify-end gap-2">
            <div
              role="group"
              aria-label="Map layer"
              className="inline-flex overflow-hidden rounded-lg border border-slate-300 bg-white/95 p-0.5 text-[11px] font-semibold shadow-sm backdrop-blur"
            >
              <button
                type="button"
                aria-pressed={mapLayer === 'street'}
                onClick={() => {
                  setMapLayer('street');
                  setTileError(false);
                }}
                className={`rounded-md px-2.5 py-1 transition ${
                  mapLayer === 'street'
                    ? 'bg-slate-900 text-white'
                    : 'text-slate-700 hover:bg-slate-100'
                }`}
              >
                Street
              </button>
              <button
                type="button"
                aria-pressed={mapLayer === 'satellite'}
                onClick={() => {
                  setMapLayer('satellite');
                  setTileError(false);
                }}
                className={`rounded-md px-2.5 py-1 transition ${
                  mapLayer === 'satellite'
                    ? 'bg-slate-900 text-white'
                    : 'text-slate-700 hover:bg-slate-100'
                }`}
              >
                Satellite
              </button>
            </div>
            <button
              type="button"
              aria-pressed={showLabels}
              onClick={() => setShowLabels((prev) => !prev)}
              className={`inline-flex items-center rounded-lg border px-2.5 py-1.5 text-[11px] font-semibold shadow-sm backdrop-blur transition ${
                showLabels
                  ? 'border-slate-900 bg-slate-900/95 text-white hover:bg-slate-800'
                  : 'border-slate-300 bg-white/95 text-slate-700 hover:bg-slate-100'
              }`}
            >
              Road &amp; Area Labels
            </button>
            {hasCoordinates ? (
              <button
                type="button"
                onClick={handleRecenterPin}
                className="inline-flex items-center gap-1.5 rounded-lg border border-slate-300 bg-white/95 px-2.5 py-1.5 text-[11px] font-semibold text-slate-800 shadow-sm backdrop-blur transition hover:border-red-300 hover:bg-red-50 hover:text-red-700"
              >
                <LocateIcon className="h-3.5 w-3.5" />
                Recenter on Pin
              </button>
            ) : null}
          </div>
          <MapContainer
            center={hasCoordinates ? [value.latitude, value.longitude] : INITIAL_MAP_CENTER}
            zoom={hasCoordinates ? STREET_MAP_ZOOM : INITIAL_MAP_ZOOM}
            maxZoom={OSM_MAX_ZOOM}
            scrollWheelZoom
            className={`h-full w-full ${mapInteractive ? 'cursor-crosshair' : ''}`}
          >
            {mapLayer === 'satellite' ? (
              <TileLayer
                key="satellite-base"
                zIndex={1}
                attribution={SATELLITE_TILE_ATTRIBUTION}
                url={SATELLITE_TILE_URL}
                maxZoom={SATELLITE_MAX_ZOOM}
                maxNativeZoom={SATELLITE_MAX_ZOOM}
                eventHandlers={{
                  tileerror: () => setTileError(true),
                  load: () => setTileError(false),
                }}
              />
            ) : (
              <TileLayer
                key="street-osm"
                zIndex={1}
                attribution={OSM_TILE_ATTRIBUTION}
                url={OSM_TILE_URL}
                maxZoom={OSM_MAX_ZOOM}
                maxNativeZoom={OSM_MAX_ZOOM}
                eventHandlers={{
                  tileerror: () => setTileError(true),
                  load: () => setTileError(false),
                }}
              />
            )}
            {showLabels ? (
              <>
                <TileLayer
                  key="reference-transportation-labels"
                  zIndex={10}
                  attribution={LABELS_ATTRIBUTION}
                  url={SATELLITE_LABELS_URL}
                  maxZoom={OSM_MAX_ZOOM}
                  maxNativeZoom={LABELS_MAX_NATIVE_ZOOM}
                  opacity={mapLayer === 'satellite' ? 0.95 : 0.85}
                />
                <TileLayer
                  key="reference-places-labels"
                  zIndex={20}
                  attribution={LABELS_ATTRIBUTION}
                  url={PLACES_LABELS_URL}
                  maxZoom={OSM_MAX_ZOOM}
                  maxNativeZoom={LABELS_MAX_NATIVE_ZOOM}
                  opacity={mapLayer === 'satellite' ? 0.95 : 0.9}
                />
              </>
            ) : null}
            <MapEventHandler
              interactive={mapInteractive}
              onSelectPoint={handleMapClick}
              onZoomChange={setMapZoom}
            />
            <MapViewController focusRequest={mapFocusRequest} />
            {hasGpsLocation && gpsLocation.accuracyMeters > 0 ? (
              <Circle
                center={[gpsLocation.latitude, gpsLocation.longitude]}
                radius={gpsLocation.accuracyMeters}
                interactive={false}
                pathOptions={{
                  color: gpsLocation.accuracyMeters > LOW_GPS_ACCURACY_METERS ? '#d97706' : '#2563eb',
                  fillColor: gpsLocation.accuracyMeters > LOW_GPS_ACCURACY_METERS ? '#fbbf24' : '#60a5fa',
                  fillOpacity: 0.16,
                  weight: 1.5,
                  dashArray: gpsLocation.accuracyMeters > LOW_GPS_ACCURACY_METERS ? '6 4' : undefined,
                }}
              />
            ) : null}
            {hasGpsLocation && pinAdjustedFromGps ? (
              <CircleMarker
                center={[gpsLocation.latitude, gpsLocation.longitude]}
                radius={5}
                interactive={false}
                pathOptions={{
                  color: '#ffffff',
                  fillColor: '#2563eb',
                  fillOpacity: 1,
                  weight: 2,
                }}
              />
            ) : null}
            {hasCoordinates ? (
              <Marker
                position={[value.latitude, value.longitude]}
                icon={deliveryPinIcon}
                draggable={mapInteractive}
                autoPan
                autoPanPadding={[32, 32]}
                eventHandlers={{ dragend: handleMarkerDragEnd }}
              >
                <Popup>
                  <div className="text-xs">
                    <div className="font-semibold text-slate-900">
                      {isConfirmed ? 'Confirmed delivery point' : 'Selected delivery point'}
                    </div>
                    <div className="font-mono text-slate-600">{formattedCoords}</div>
                    {mapInteractive ? (
                      <div className="mt-0.5 text-[11px] text-slate-500">
                        Drag pin to adjust location
                      </div>
                    ) : null}
                  </div>
                </Popup>
              </Marker>
            ) : null}
          </MapContainer>
        </div>

        {tileError ? (
          <div
            role="status"
            className="flex items-center gap-1.5 border-t border-amber-200 bg-amber-50 px-3.5 py-1.5 text-[11px] text-amber-800"
          >
            <AlertIcon className="h-3.5 w-3.5 shrink-0 text-amber-600" />
            <span>
              Some map tiles could not be loaded. Check your connection or switch between Street and
              Satellite view.
            </span>
          </div>
        ) : null}

        <div className="flex flex-wrap items-center justify-between gap-2 border-t border-slate-200 bg-slate-50 px-3.5 py-2 text-[11px] text-slate-600">
          <span className="flex flex-wrap items-center gap-2">
            <span>
              {isConfirmed
                ? 'Location locked. Click "Change Location" to move the pin.'
                : hasCoordinates
                  ? mapZoom < MIN_STREET_VISIBLE_ZOOM
                    ? 'Zoom in or switch to Satellite view to see exact buildings and lanes.'
                    : 'Click the map or drag the pin tip onto your exact building or gate.'
                  : 'No pin selected yet. Search an address, use your current location, or click the map.'}
            </span>
            {hasCoordinates && selectedMatchMeta ? (
              <MatchPrecisionBadge
                result={selectedMatchMeta}
                forceApproximate={Boolean(selectedMatchMeta?.isFallback)}
                useReverseLabel={
                  value?.source === 'gps' ||
                  value?.source === 'map' ||
                  Boolean(selectedMatchMeta?.isFallback)
                }
              />
            ) : null}
            {hasCoordinates && gpsAccuracy != null ? (
              <span
                className={`inline-flex items-center rounded-full border px-2 py-0.5 text-[10px] font-semibold ${gpsTier.classes}`}
              >
                {gpsTier.label}
              </span>
            ) : null}
          </span>
          <span>
            Geocoding by{' '}
            <a
              href="https://nominatim.openstreetmap.org/"
              target="_blank"
              rel="noreferrer"
              className="underline hover:text-slate-900"
            >
              Nominatim
            </a>
          </span>
        </div>
        {hasGpsLocation && gpsLocation.accuracyMeters != null && gpsLocation.accuracyMeters > LOW_GPS_ACCURACY_METERS ? (
          <div
            role="status"
            className="flex flex-wrap items-center justify-between gap-2 border-t border-amber-200 bg-amber-50 px-3.5 py-2 text-[11px] text-amber-800"
          >
            <span className="flex min-w-0 flex-1 items-start gap-1.5">
              <AlertIcon className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-600" />
              <span>
                GPS accuracy (±{gpsLocation.accuracyMeters} m) is insufficient for house-level
                placement — your browser may be using Wi-Fi or IP location. Switch to Satellite view
                and drag the pin onto your building entrance or gate.
              </span>
            </span>
            <button
              type="button"
              onClick={handleUseCurrentLocation}
              disabled={disabled || isConfirmed || locating}
              className="shrink-0 rounded-lg border border-amber-300 bg-white px-2.5 py-1 text-[11px] font-semibold text-amber-800 transition hover:bg-amber-100 disabled:opacity-50"
            >
              Retry Location
            </button>
          </div>
        ) : null}
      </div>

      {/* Separated Location State Summary */}
      {hasCoordinates || hasGpsLocation || selectedMatchMeta ? (
        <dl
          data-testid="location-separation-panel"
          aria-label="Location verification summary"
          className="grid gap-2 rounded-xl border border-slate-200 bg-white p-3 text-[11px] sm:grid-cols-3"
        >
          <div className="space-y-0.5">
            <dt className="font-semibold text-slate-500">1. GPS Detected Location</dt>
            <dd className="font-mono text-slate-800">
              {formattedGpsCoords ? (
                <>
                  <div>{formattedGpsCoords}</div>
                  <div className="font-sans text-[10px] text-slate-500">
                    {gpsLocation.accuracyMeters != null
                      ? `Accuracy: ±${gpsLocation.accuracyMeters} m${
                          gpsLocation.accuracyMeters > LOW_GPS_ACCURACY_METERS
                            ? ' (not house-level)'
                            : ''
                        }`
                      : 'Accuracy unavailable'}
                  </div>
                </>
              ) : (
                <span className="font-sans text-slate-500">Not detected</span>
              )}
            </dd>
          </div>
          <div className="space-y-0.5">
            <dt className="font-semibold text-slate-500">2. Geocoded Address Match</dt>
            <dd className="text-slate-800">
              {selectedMatchMeta?.displayName ? (
                <>
                  <div className="line-clamp-2">{selectedMatchMeta.displayName}</div>
                  <div className="mt-0.5">
                    <MatchPrecisionBadge
                      result={selectedMatchMeta}
                      forceApproximate={Boolean(selectedMatchMeta?.isFallback)}
                      useReverseLabel={
                        value?.source === 'gps' ||
                        value?.source === 'map' ||
                        Boolean(selectedMatchMeta?.isFallback)
                      }
                    />
                  </div>
                </>
              ) : (
                <span className="text-slate-500">
                  {reverseGeocoding ? 'Resolving...' : 'Not resolved yet'}
                </span>
              )}
            </dd>
          </div>
          <div className="space-y-0.5">
            <dt className="font-semibold text-slate-500">3. Delivery Entrance Pin</dt>
            <dd className="font-mono text-slate-800">
              {formattedCoords ? (
                <>
                  <div>{formattedCoords}</div>
                  <div className="font-sans text-[10px] text-slate-600">
                    {isConfirmed
                      ? 'Customer confirmed'
                      : pinAdjustedFromGps
                        ? 'Manually moved from GPS · unconfirmed'
                        : 'Awaiting customer confirmation'}
                  </div>
                </>
              ) : (
                <span className="font-sans text-slate-500">Not placed yet</span>
              )}
            </dd>
          </div>
        </dl>
      ) : null}

      {/* Selected Address & Coordinates */}
      <div className="grid gap-3 sm:grid-cols-3">
        <div className="sm:col-span-2">
          <label htmlFor="order-address" className="block text-xs font-semibold text-slate-700">
            Delivery Address
          </label>
          <input
            id="order-address"
            type="text"
            required
            maxLength={500}
            value={value.address}
            onChange={handleAddressChange}
            disabled={disabled || isConfirmed}
            placeholder="Add flat, floor, landmark, street, and city"
            className="mt-1 w-full rounded-xl border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 placeholder-slate-400 focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100 disabled:bg-slate-100 disabled:text-slate-600"
          />
          {reverseGeocoding ? (
            <p className="mt-1 text-[11px] text-slate-500">Looking up street address...</p>
          ) : null}
          {!reverseGeocoding && (value.address.trim() || selectedMatchMeta) ? (
            <AddressHierarchySummary addressText={value.address} result={selectedMatchMeta} />
          ) : null}
          {addressVerificationWarning ? (
            <div
              role="status"
              className="mt-1.5 flex items-start gap-1.5 rounded-lg border border-amber-200 bg-amber-50 px-2.5 py-1.5 text-[11px] text-amber-800"
            >
              <AlertIcon className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-600" />
              <span>{addressVerificationWarning}</span>
            </div>
          ) : reverseNote && !reverseGeocoding ? (
            <p className="mt-1 text-[11px] text-amber-700">{reverseNote}</p>
          ) : null}
        </div>

        <div>
          <span className="block text-xs font-semibold text-slate-700">Selected Coordinates</span>
          <div
            data-testid="selected-coordinates"
            className={`mt-1 flex min-h-[38px] items-center rounded-xl border px-3 py-2 font-mono text-xs ${
              hasCoordinates
                ? 'border-slate-300 bg-white text-slate-800'
                : 'border-dashed border-slate-300 bg-slate-100/70 text-slate-500'
            }`}
          >
            {formattedCoords || 'Not selected yet'}
          </div>
        </div>
      </div>

      {/* Confirmation Bar */}
      {isConfirmed ? (
        <div className="flex flex-wrap items-start justify-between gap-3 rounded-xl border border-emerald-200 bg-emerald-50 px-4 py-3">
          <div className="min-w-0 flex-1 space-y-1">
            <div className="flex flex-wrap items-center gap-2 text-xs font-semibold text-emerald-800">
              <CheckCircleIcon className="h-4 w-4 shrink-0 text-emerald-600" />
              Delivery location confirmed
              {hasApproximateSource ? (
                <span className="rounded-full border border-amber-200 bg-amber-50 px-2 py-0.5 text-[10px] font-semibold text-amber-800">
                  Manually verified pin (approximate source)
                </span>
              ) : null}
            </div>
            <p className="break-words text-xs text-emerald-950">{value.address}</p>
            <p className="font-mono text-[11px] text-emerald-800">
              Confirmed Pin: {formattedCoords}
            </p>
          </div>
          <button
            type="button"
            onClick={handleChangeLocation}
            disabled={disabled}
            className="shrink-0 rounded-xl border border-emerald-300 bg-white px-3.5 py-2 text-xs font-semibold text-emerald-800 shadow-xs transition hover:bg-emerald-100 disabled:opacity-50"
          >
            Change Location
          </button>
        </div>
      ) : (
        <div className="space-y-3 rounded-xl border border-slate-200 bg-white px-4 py-3">
          {hasCoordinates && value.address.trim().length > 0 ? (
            <label
              htmlFor="confirm-entrance-checkbox"
              className="flex cursor-pointer items-start gap-2.5 text-xs text-slate-800"
            >
              <input
                id="confirm-entrance-checkbox"
                type="checkbox"
                checked={entranceVerified}
                disabled={disabled}
                onChange={(e) => setEntranceVerified(e.target.checked)}
                className="mt-0.5 h-4 w-4 rounded border-slate-300 text-red-600 focus:ring-red-500"
              />
              <span>
                I confirm this map pin (
                <span className="font-mono text-[11px] font-semibold text-slate-900">
                  {formattedCoords}
                </span>
                ) marks my exact delivery entrance or gate.
                {hasApproximateSource ? (
                  <span className="block text-[11px] text-amber-700">
                    Note: The automatic GPS/search match is approximate — please check the pin on
                    Street or Satellite view before confirming.
                  </span>
                ) : null}
              </span>
            </label>
          ) : (
            <p className="text-xs text-slate-600">
              {!hasCoordinates
                ? 'Select a delivery point on the map to continue.'
                : 'Enter or review your delivery address to confirm.'}
            </p>
          )}
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span className="text-[11px] text-slate-500">
              Order placement stays disabled until you confirm your delivery entrance.
            </span>
            <button
              type="button"
              onClick={handleConfirmLocation}
              disabled={!canConfirm}
              className="shrink-0 rounded-xl bg-slate-900 px-4 py-2 text-xs font-semibold text-white shadow-xs transition hover:bg-slate-800 disabled:cursor-not-allowed disabled:opacity-40"
            >
              Confirm Delivery Location
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
