import { isValidCoordinates } from './mapUtils.js';

export const GOOGLE_INITIAL_CENTER = { lat: 20.5937, lng: 78.9629 };
export const GOOGLE_INITIAL_ZOOM = 5;
export const GOOGLE_BROAD_AREA_ZOOM = 16;
export const GOOGLE_LOCALITY_ZOOM = 17;
export const GOOGLE_STREET_ZOOM = 18;
export const GOOGLE_MAX_ZOOM = 19;

const MAX_ADDRESS_LENGTH = 500;

/**
 * Reads the configured browser Google Maps API key without ever logging or exposing it.
 * Returns an empty string when not configured so the app stays on the Leaflet fallback.
 */
export function getGoogleMapsApiKey() {
  const raw = import.meta.env.VITE_GOOGLE_MAPS_API_KEY;
  return typeof raw === 'string' ? raw.trim() : '';
}

/**
 * Reads the optional Cloud Map ID used for AdvancedMarkerElement.
 */
export function getGoogleMapsMapId() {
  const raw = import.meta.env.VITE_GOOGLE_MAPS_MAP_ID;
  return typeof raw === 'string' ? raw.trim() : '';
}

function getComponentValue(components, typeCandidates) {
  if (!Array.isArray(components)) {
    return null;
  }
  for (const type of typeCandidates) {
    const match = components.find((comp) => Array.isArray(comp?.types) && comp.types.includes(type));
    const text = match?.longText || match?.long_name || match?.shortText || match?.short_name;
    if (typeof text === 'string' && text.trim()) {
      return text.trim();
    }
  }
  return null;
}

/**
 * Normalizes Google Places API (New) `addressComponents` or Geocoder `address_components`
 * into the same structured shape expected by `parseAddressBreakdown`.
 * Never invents missing address fields.
 */
export function normalizeGoogleAddressComponents(components) {
  if (!Array.isArray(components) || components.length === 0) {
    return null;
  }

  const streetNumber = getComponentValue(components, ['street_number']);
  const premise = getComponentValue(components, ['premise', 'subpremise']);
  const route = getComponentValue(components, ['route']);
  const sublocality = getComponentValue(components, [
    'neighborhood',
    'sublocality_level_2',
    'sublocality_level_1',
    'sublocality',
  ]);
  const locality = getComponentValue(components, ['locality']);
  const district = getComponentValue(components, [
    'administrative_area_level_3',
    'administrative_area_level_2',
  ]);
  const state = getComponentValue(components, ['administrative_area_level_1']);
  const postcode = getComponentValue(components, ['postal_code']);
  const country = getComponentValue(components, ['country']);

  const normalized = {};
  if (streetNumber) normalized.house_number = streetNumber;
  if (premise) normalized.building = premise;
  if (route) normalized.road = route;
  if (sublocality) normalized.suburb = sublocality;
  if (locality) normalized.city = locality;
  if (district) normalized.state_district = district;
  if (state) normalized.state = state;
  if (postcode) normalized.postcode = postcode;
  if (country) normalized.country = country;

  return Object.keys(normalized).length > 0 ? normalized : null;
}

function readLatLng(location) {
  if (!location) {
    return null;
  }
  const lat = typeof location.lat === 'function' ? location.lat() : location.lat;
  const lng = typeof location.lng === 'function' ? location.lng() : location.lng;
  if (!isValidCoordinates(lat, lng)) {
    return null;
  }
  return {
    latitude: Number(lat.toFixed(6)),
    longitude: Number(lng.toFixed(6)),
  };
}

/**
 * Maps Google geometry.location_type / address components honestly to precision metadata.
 * Never claims an approximate, geometric-center, or broad area result is an exact house match.
 */
export function getGoogleMatchPrecision({ locationType = '', address = null, types = [] } = {}) {
  const normalizedType = typeof locationType === 'string' ? locationType.trim().toUpperCase() : '';
  const typeSet = new Set(Array.isArray(types) ? types.map((t) => String(t).toLowerCase()) : []);
  const hasHouseNumber = Boolean(address?.house_number || address?.building);
  const hasRoad = Boolean(address?.road);

  if (
    normalizedType === 'ROOFTOP' ||
    (hasHouseNumber && (typeSet.has('street_address') || typeSet.has('premise') || typeSet.has('subpremise')))
  ) {
    return {
      precision: 'building',
      label: 'Building',
      zoom: GOOGLE_STREET_ZOOM,
      isApproximate: false,
    };
  }

  if (normalizedType === 'RANGE_INTERPOLATED' || (typeSet.has('route') && hasRoad)) {
    return {
      precision: 'street',
      label: 'Street',
      zoom: GOOGLE_STREET_ZOOM,
      isApproximate: false,
    };
  }

  if (
    typeSet.has('neighborhood') ||
    typeSet.has('sublocality') ||
    typeSet.has('sublocality_level_1') ||
    typeSet.has('sublocality_level_2') ||
    Boolean(address?.suburb)
  ) {
    return {
      precision: 'area',
      label: 'Approximate Location',
      zoom: GOOGLE_LOCALITY_ZOOM,
      isApproximate: true,
    };
  }

  return {
    precision: 'area',
    label: 'Approximate Location',
    zoom: GOOGLE_BROAD_AREA_ZOOM,
    isApproximate: true,
  };
}

/**
 * Normalizes a Google Geocoder result into Tomato Live's shared match format.
 */
export function normalizeGoogleGeocoderResult(result) {
  const coords = readLatLng(result?.geometry?.location);
  const displayName =
    typeof result?.formatted_address === 'string'
      ? result.formatted_address.trim().slice(0, MAX_ADDRESS_LENGTH)
      : '';
  if (!coords || !displayName) {
    return null;
  }

  const address = normalizeGoogleAddressComponents(result?.address_components);
  const types = Array.isArray(result?.types) ? result.types : [];
  const locationType = result?.geometry?.location_type || '';
  const meta = getGoogleMatchPrecision({ locationType, address, types });

  return {
    id: result?.place_id || `${coords.latitude},${coords.longitude}`,
    displayName,
    latitude: coords.latitude,
    longitude: coords.longitude,
    address,
    types,
    locationType,
    provider: 'google',
    precision: meta.precision,
    precisionLabel: meta.label,
    zoom: meta.zoom,
    isApproximate: meta.isApproximate,
  };
}

/**
 * Normalizes a Google Places API (New) Place object after fetchFields().
 */
export function normalizeGooglePlaceResult(place) {
  const coords = readLatLng(place?.location);
  const displayName =
    typeof place?.formattedAddress === 'string'
      ? place.formattedAddress.trim().slice(0, MAX_ADDRESS_LENGTH)
      : typeof place?.displayName === 'string'
        ? place.displayName.trim().slice(0, MAX_ADDRESS_LENGTH)
        : '';
  if (!coords || !displayName) {
    return null;
  }

  const address = normalizeGoogleAddressComponents(place?.addressComponents);
  const types = Array.isArray(place?.types) ? place.types : [];
  // Places API (New) does not return Geocoder location_type; rely strictly on actual address/types.
  const meta = getGoogleMatchPrecision({ locationType: '', address, types });

  return {
    id: place?.id || `${coords.latitude},${coords.longitude}`,
    displayName,
    latitude: coords.latitude,
    longitude: coords.longitude,
    address,
    types,
    locationType: '',
    provider: 'google',
    precision: meta.precision,
    precisionLabel: meta.label,
    zoom: meta.zoom,
    isApproximate: meta.isApproximate,
  };
}
