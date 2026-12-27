import { useCallback, useEffect, useRef, useState } from 'react';
import {
  APIProvider,
  AdvancedMarker,
  Map,
  Marker,
  useMap,
  useMapsLibrary,
} from '@vis.gl/react-google-maps';
import {
  formatCoordinates,
  parseAddressBreakdown,
  resolvePreferredAddress,
} from '../utils/geocoding.js';
import {
  GOOGLE_BROAD_AREA_ZOOM,
  GOOGLE_INITIAL_CENTER,
  GOOGLE_INITIAL_ZOOM,
  GOOGLE_LOCALITY_ZOOM,
  GOOGLE_MAX_ZOOM,
  GOOGLE_STREET_ZOOM,
  getGoogleMapsApiKey,
  getGoogleMapsMapId,
  normalizeGoogleGeocoderResult,
  normalizeGooglePlaceResult,
} from '../utils/googleMaps.js';
import { isValidCoordinates } from '../utils/mapUtils.js';
import {
  AlertIcon,
  CheckCircleIcon,
  LocateIcon,
  SearchIcon,
  TrackingIcon,
} from './Icons.jsx';
import { EMPTY_DELIVERY_LOCATION } from './LeafletDeliveryLocationPicker.jsx';

const LOW_GPS_ACCURACY_METERS = 100;
const MIN_STREET_VISIBLE_ZOOM = 17;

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
  return error?.code === 1 ? 'GPS permission denied' : 'GPS unavailable';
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

function GooglePrecisionBadge({ result }) {
  if (!result) {
    return null;
  }
  const precision = result.precision || 'area';
  const label = result.precisionLabel || 'Approximate Location';
  const classes =
    precision === 'building'
      ? 'border-emerald-200 bg-emerald-50 text-emerald-700'
      : precision === 'street'
        ? 'border-sky-200 bg-sky-50 text-sky-700'
        : 'border-amber-200 bg-amber-50 text-amber-800';
  return (
    <span
      className={`inline-flex shrink-0 items-center rounded-full border px-2 py-0.5 text-[10px] font-semibold ${classes}`}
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

/**
 * Syncs imperative Google Maps camera position and renders the GPS accuracy circle
 * and raw GPS dot overlay without interfering with clicks on the map.
 */
function GoogleMapEffects({ focusRequest, gpsLocation, pinAdjustedFromGps }) {
  const map = useMap();
  const circleRef = useRef(null);
  const dotRef = useRef(null);

  useEffect(() => {
    if (!map || !focusRequest || !isValidCoordinates(focusRequest.latitude, focusRequest.longitude)) {
      return;
    }
    const target = { lat: focusRequest.latitude, lng: focusRequest.longitude };
    if (focusRequest.mode === 'zoom') {
      const targetZoom = Math.min(focusRequest.zoom ?? GOOGLE_STREET_ZOOM, GOOGLE_MAX_ZOOM);
      map.setCenter?.(target);
      map.setZoom?.(targetZoom);
      return;
    }
    map.panTo?.(target);
  }, [map, focusRequest]);

  useEffect(() => {
    const gm = typeof window !== 'undefined' ? window.google?.maps : null;
    if (!map || !gm?.Circle || !gpsLocation || !gpsLocation.accuracyMeters) {
      if (circleRef.current) {
        circleRef.current.setMap(null);
        circleRef.current = null;
      }
      return undefined;
    }

    const isPoor = gpsLocation.accuracyMeters > LOW_GPS_ACCURACY_METERS;
    const options = {
      map,
      center: { lat: gpsLocation.latitude, lng: gpsLocation.longitude },
      radius: gpsLocation.accuracyMeters,
      clickable: false,
      strokeColor: isPoor ? '#d97706' : '#2563eb',
      strokeOpacity: 0.9,
      strokeWeight: 1.5,
      fillColor: isPoor ? '#fbbf24' : '#60a5fa',
      fillOpacity: 0.16,
    };

    if (!circleRef.current) {
      circleRef.current = new gm.Circle(options);
    } else {
      circleRef.current.setOptions(options);
    }

    return () => {
      if (circleRef.current) {
        circleRef.current.setMap(null);
        circleRef.current = null;
      }
    };
  }, [map, gpsLocation]);

  useEffect(() => {
    const gm = typeof window !== 'undefined' ? window.google?.maps : null;
    if (!map || !gm?.Marker || !gpsLocation || !pinAdjustedFromGps) {
      if (dotRef.current) {
        dotRef.current.setMap(null);
        dotRef.current = null;
      }
      return undefined;
    }

    const icon = {
      path: gm.SymbolPath?.CIRCLE ?? 0,
      scale: 5,
      fillColor: '#2563eb',
      fillOpacity: 1,
      strokeColor: '#ffffff',
      strokeWeight: 2,
    };
    const options = {
      map,
      position: { lat: gpsLocation.latitude, lng: gpsLocation.longitude },
      clickable: false,
      title: 'Raw GPS detected location',
      icon,
    };

    if (!dotRef.current) {
      dotRef.current = new gm.Marker(options);
    } else {
      dotRef.current.setOptions(options);
    }

    return () => {
      if (dotRef.current) {
        dotRef.current.setMap(null);
        dotRef.current = null;
      }
    };
  }, [map, gpsLocation, pinAdjustedFromGps]);

  return null;
}

function GoogleLocationPickerInner({
  value = EMPTY_DELIVERY_LOCATION,
  onChange,
  disabled = false,
  resetKey = null,
  mapId = '',
}) {
  const placesLib = useMapsLibrary('places');
  const geocodingLib = useMapsLibrary('geocoding');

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
  const [mapLayer, setMapLayer] = useState('street');
  const [mapZoom, setMapZoom] = useState(GOOGLE_INITIAL_ZOOM);
  const [mapFocusRequest, setMapFocusRequest] = useState(null);

  // Three strictly separated states (matching LeafletDeliveryLocationPicker):
  const [gpsLocation, setGpsLocation] = useState(null);
  const [gpsAccuracy, setGpsAccuracy] = useState(null);
  const [gpsStatus, setGpsStatus] = useState(null);
  const [entranceVerified, setEntranceVerified] = useState(false);

  const epochRef = useRef(0);
  const focusSeqRef = useRef(0);
  const latestValueRef = useRef(value);
  const addressEditedRef = useRef(false);
  const sessionTokenRef = useRef(null);

  latestValueRef.current = value;

  const hasCoordinates = isValidCoordinates(value?.latitude, value?.longitude);
  const isConfirmed = Boolean(value?.confirmed) && hasCoordinates;
  const mapInteractive = !disabled && !isConfirmed;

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
      setMapZoom(Math.min(zoom, GOOGLE_MAX_ZOOM));
    }
  }, []);

  const cancelPending = useCallback(() => {
    epochRef.current += 1;
    sessionTokenRef.current = null;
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
    setMapZoom(GOOGLE_INITIAL_ZOOM);
    setMapFocusRequest(null);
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
      const locationChangeLabel = source === 'gps' ? 'current GPS location' : 'new pin location';

      if (!geocodingLib?.Geocoder) {
        if (!preserveManualAddress) {
          setReverseNote(
            'Geocoding library is still loading. Coordinates are saved — enter your delivery address below.'
          );
        }
        return;
      }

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
        const geocoder = new geocodingLib.Geocoder();
        const response = await geocoder.geocode({
          location: { lat: latitude, lng: longitude },
        });
        if (epochRef.current !== epoch) {
          return;
        }
        const firstResult = Array.isArray(response?.results) ? response.results[0] : null;
        const normalized = firstResult ? normalizeGoogleGeocoderResult(firstResult) : null;

        if (normalized?.displayName) {
          setSelectedMatchMeta(normalized);
          if (preserveManualAddress || addressEditedRef.current) {
            setAddressVerificationWarning(
              `Moved to ${locationChangeLabel}. Your manually entered address was kept — please verify it matches this location. (Map reports: ${normalized.displayName})`
            );
          } else {
            emitChange({ address: normalized.displayName });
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
      } catch {
        if (epochRef.current !== epoch) {
          return;
        }
        if (preserveManualAddress || addressEditedRef.current) {
          setAddressVerificationWarning(
            `Moved to ${locationChangeLabel}. Your manually entered address was kept — please verify it matches this location.`
          );
        } else {
          setReverseNote(
            'Could not look up the address automatically. Coordinates are saved — please enter your delivery address below.'
          );
        }
      } finally {
        if (epochRef.current === epoch) {
          setReverseGeocoding(false);
        }
      }
    },
    [emitChange, geocodingLib]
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
      setSelectedMatchMeta(null);
      setSearchError(null);
      setReverseNote(null);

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
            ? GOOGLE_BROAD_AREA_ZOOM
            : GOOGLE_LOCALITY_ZOOM;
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

    epochRef.current += 1;
    sessionTokenRef.current = null;
    setSearching(false);
    setReverseGeocoding(false);
    setGeoError(null);
    setSearchError(null);
    setSuggestions([]);
    setHasSearched(false);

    if (typeof navigator === 'undefined' || !navigator.geolocation) {
      setGpsStatus('GPS unavailable');
      setGeoError(
        'GPS unavailable: Geolocation is not supported by your browser. Please search for an address or click on the map.'
      );
      return;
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

    if (!placesLib?.AutocompleteSuggestion) {
      setSearchError(
        'Places search is still loading. Please wait a moment and try again.'
      );
      return;
    }

    epochRef.current += 1;
    const requestEpoch = epochRef.current;
    setSearching(true);
    setHasSearched(false);

    try {
      if (!sessionTokenRef.current && placesLib.AutocompleteSessionToken) {
        sessionTokenRef.current = new placesLib.AutocompleteSessionToken();
      }
      const request = {
        input: trimmed,
        includedRegionCodes: ['in'],
      };
      if (sessionTokenRef.current) {
        request.sessionToken = sessionTokenRef.current;
      }

      const response = await placesLib.AutocompleteSuggestion.fetchAutocompleteSuggestions(request);
      if (epochRef.current !== requestEpoch) {
        return;
      }

      const list = Array.isArray(response?.suggestions)
        ? response.suggestions
            .filter((item) => item?.placePrediction)
            .map((item, idx) => {
              const pred = item.placePrediction;
              const text =
                typeof pred.text?.text === 'string'
                  ? pred.text.text
                  : typeof pred.text === 'string'
                    ? pred.text
                    : typeof pred.mainText?.text === 'string'
                      ? pred.mainText.text
                      : typeof pred.text?.toString === 'function' &&
                          pred.text.toString !== Object.prototype.toString
                        ? pred.text.toString()
                        : '';
              if (!text.trim()) {
                return null;
              }
              return {
                id: pred.placeId || `google-pred-${idx}`,
                label: text.trim(),
                placePrediction: pred,
              };
            })
            .filter(Boolean)
        : [];

      setSuggestions(list);
      setHasSearched(true);
    } catch {
      if (epochRef.current !== requestEpoch) {
        return;
      }
      setSuggestions([]);
      setHasSearched(false);
      setSearchError(
        'Unable to search addresses with Google Places right now. Please try again or pick on the map.'
      );
    } finally {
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

  const handleSelectSuggestion = async (suggestion) => {
    if (disabled || isConfirmed || !suggestion?.placePrediction) {
      return;
    }

    epochRef.current += 1;
    const requestEpoch = epochRef.current;
    setSearching(true);
    setSearchError(null);
    setGeoError(null);
    setSuggestions([]);
    setHasSearched(false);

    try {
      const place = suggestion.placePrediction.toPlace();
      await place.fetchFields({
        fields: ['location', 'formattedAddress', 'addressComponents', 'displayName', 'types'],
      });
      if (epochRef.current !== requestEpoch) {
        return;
      }
      // Reset session token after place selection per Places API (New) billing guidance.
      sessionTokenRef.current = null;

      const normalized = normalizeGooglePlaceResult(place);
      if (!normalized) {
        setSearchError('Selected place did not include valid coordinates. Please try another match.');
        return;
      }

      const preferred = resolvePreferredAddress(searchQuery, normalized.displayName);
      setSelectedMatchMeta(normalized);
      setAddressVerificationWarning(null);
      setEntranceVerified(false);
      setGpsStatus(null);
      addressEditedRef.current = false;

      if (normalized.isApproximate && preferred.preservedUserAddress) {
        setReverseNote(
          'Approximate Location — exact house/block was not confirmed. Kept your full Delivery Address. Check the pin on Satellite view and drag it onto your building entrance.'
        );
      } else if (normalized.isApproximate) {
        setReverseNote(
          'Approximate Location — zoom in or switch to Satellite view and drag the pin onto your building entrance.'
        );
      } else if (preferred.preservedUserAddress) {
        setReverseNote(
          'Kept your full searched address because the place match was less specific. You can edit it below if needed.'
        );
      } else {
        setReverseNote(null);
      }

      if (!preferred.preservedUserAddress) {
        setSearchQuery(normalized.displayName);
      }

      emitChange({
        address: preferred.address,
        latitude: normalized.latitude,
        longitude: normalized.longitude,
        confirmed: false,
        source: 'search',
      });

      queueMapFocus(normalized.latitude, normalized.longitude, {
        mode: 'zoom',
        zoom: normalized.zoom,
      });
    } catch {
      if (epochRef.current !== requestEpoch) {
        return;
      }
      setSearchError(
        'Could not load coordinates for the selected address. Please try again or pick on the map.'
      );
    } finally {
      if (epochRef.current === requestEpoch) {
        setSearching(false);
      }
    }
  };

  const handleMapClick = useCallback(
    (event) => {
      if (!mapInteractive) {
        return;
      }
      const latLng = event?.detail?.latLng;
      if (latLng && isValidCoordinates(latLng.lat, latLng.lng)) {
        setGeoError(null);
        selectPoint(latLng.lat, latLng.lng, 'map');
      }
    },
    [mapInteractive, selectPoint]
  );

  const handleMarkerDragEnd = useCallback(
    (event) => {
      if (!mapInteractive) {
        return;
      }
      const latLng = event?.latLng;
      const lat = typeof latLng?.lat === 'function' ? latLng.lat() : latLng?.lat;
      const lng = typeof latLng?.lng === 'function' ? latLng.lng() : latLng?.lng;
      if (isValidCoordinates(lat, lng)) {
        setGeoError(null);
        selectPoint(lat, lng, 'map');
      }
    },
    [mapInteractive, selectPoint]
  );

  const handleRecenterPin = () => {
    if (!hasCoordinates) {
      return;
    }
    const preferredZoom = selectedMatchMeta?.zoom ?? GOOGLE_STREET_ZOOM;
    queueMapFocus(value.latitude, value.longitude, {
      mode: 'zoom',
      zoom: Math.max(mapZoom, preferredZoom),
    });
  };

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
    Boolean(selectedMatchMeta?.isApproximate) ||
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
            Powered by Google Maps. Search an address, use your current location, or drag the pin.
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
              placeholder="House, block, sector, street, landmark, or pincode"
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
              className="flex w-full items-start gap-2.5 px-3.5 py-2.5 text-left text-xs transition hover:bg-red-50"
            >
              <TrackingIcon className="mt-0.5 h-3.5 w-3.5 shrink-0 text-red-500" />
              <span className="min-w-0 flex-1 text-slate-800">{item.label}</span>
            </button>
          ))}
        </div>
      ) : hasSearched && !searching && !searchError ? (
        <p className="rounded-xl border border-slate-200 bg-white px-3.5 py-2.5 text-xs text-slate-600">
          No matching locations found. Try a broader search or click directly on the map.
        </p>
      ) : null}

      {/* Interactive Google Map */}
      <div className="isolate overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-xs">
        <div className="relative z-10 h-72 w-full sm:h-96">
          <div className="absolute right-3 top-3 z-[11] flex flex-wrap items-center justify-end gap-2">
            <div
              role="group"
              aria-label="Map layer"
              className="inline-flex overflow-hidden rounded-lg border border-slate-300 bg-white/95 p-0.5 text-[11px] font-semibold shadow-sm backdrop-blur"
            >
              <button
                type="button"
                aria-pressed={mapLayer === 'street'}
                onClick={() => setMapLayer('street')}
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
                onClick={() => setMapLayer('satellite')}
                className={`rounded-md px-2.5 py-1 transition ${
                  mapLayer === 'satellite'
                    ? 'bg-slate-900 text-white'
                    : 'text-slate-700 hover:bg-slate-100'
                }`}
              >
                Satellite
              </button>
            </div>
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

          <Map
            defaultCenter={hasCoordinates ? { lat: value.latitude, lng: value.longitude } : GOOGLE_INITIAL_CENTER}
            defaultZoom={hasCoordinates ? GOOGLE_STREET_ZOOM : GOOGLE_INITIAL_ZOOM}
            maxZoom={GOOGLE_MAX_ZOOM}
            mapId={mapId || undefined}
            mapTypeId={mapLayer === 'satellite' ? 'hybrid' : 'roadmap'}
            mapTypeControl={false}
            streetViewControl={false}
            fullscreenControl={false}
            gestureHandling="greedy"
            onClick={handleMapClick}
            onZoomChanged={(ev) => {
              const nextZoom = ev?.detail?.zoom;
              if (typeof nextZoom === 'number' && Number.isFinite(nextZoom)) {
                setMapZoom(nextZoom);
              }
            }}
            style={{ width: '100%', height: '100%' }}
          >
            <GoogleMapEffects
              focusRequest={mapFocusRequest}
              gpsLocation={hasGpsLocation ? gpsLocation : null}
              pinAdjustedFromGps={pinAdjustedFromGps}
            />
            {hasCoordinates ? (
              mapId ? (
                <AdvancedMarker
                  position={{ lat: value.latitude, lng: value.longitude }}
                  draggable={mapInteractive}
                  onDragEnd={handleMarkerDragEnd}
                  title={isConfirmed ? 'Confirmed delivery entrance' : 'Drag to delivery entrance'}
                />
              ) : (
                <Marker
                  position={{ lat: value.latitude, lng: value.longitude }}
                  draggable={mapInteractive}
                  onDragEnd={handleMarkerDragEnd}
                  title={isConfirmed ? 'Confirmed delivery entrance' : 'Drag to delivery entrance'}
                />
              )
            ) : null}
          </Map>
        </div>

        <div className="flex flex-wrap items-center justify-between gap-2 border-t border-slate-200 bg-slate-50 px-3.5 py-2 text-[11px] text-slate-600">
          <span className="flex flex-wrap items-center gap-2">
            <span>
              {isConfirmed
                ? 'Location locked. Click "Change Location" to move the pin.'
                : hasCoordinates
                  ? mapZoom < MIN_STREET_VISIBLE_ZOOM
                    ? 'Zoom in or switch to Satellite view to see exact buildings and lanes.'
                    : 'Click the map or drag the pin onto your exact building entrance or gate.'
                  : 'No pin selected yet. Search an address, use your current location, or click the map.'}
            </span>
            {hasCoordinates && selectedMatchMeta ? (
              <GooglePrecisionBadge result={selectedMatchMeta} />
            ) : null}
            {hasCoordinates && gpsAccuracy != null ? (
              <span
                className={`inline-flex items-center rounded-full border px-2 py-0.5 text-[10px] font-semibold ${gpsTier.classes}`}
              >
                {gpsTier.label}
              </span>
            ) : null}
          </span>
          <span>Google Maps Platform</span>
        </div>

        {hasGpsLocation &&
        gpsLocation.accuracyMeters != null &&
        gpsLocation.accuracyMeters > LOW_GPS_ACCURACY_METERS ? (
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
                    <GooglePrecisionBadge result={selectedMatchMeta} />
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

/**
 * Google Maps delivery location picker using official Maps JavaScript API, Places API (New),
 * and Geocoding API. Never logs or exposes API keys; falls back cleanly on load/auth failures.
 */
export default function GoogleDeliveryLocationPicker({ onFallback, ...props }) {
  const apiKey = getGoogleMapsApiKey();
  const mapId = getGoogleMapsMapId();

  useEffect(() => {
    if (typeof window === 'undefined' || !onFallback) {
      return undefined;
    }
    const previous = window.gm_authFailure;
    window.gm_authFailure = () => {
      onFallback('Google Maps authentication failed. Switched to OpenStreetMap fallback.');
    };
    return () => {
      window.gm_authFailure = previous;
    };
  }, [onFallback]);

  if (!apiKey) {
    return null;
  }

  return (
    <APIProvider
      apiKey={apiKey}
      libraries={['places', 'geocoding']}
      onError={() => {
        onFallback?.('Google Maps could not load. Switched to OpenStreetMap fallback.');
      }}
    >
      <GoogleLocationPickerInner {...props} mapId={mapId} />
    </APIProvider>
  );
}
