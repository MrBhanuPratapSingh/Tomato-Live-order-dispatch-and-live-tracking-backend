import { isValidCoordinates } from './mapUtils.js';

const DEFAULT_GEOCODING_BASE_URL = 'https://nominatim.openstreetmap.org';
const MIN_REQUEST_INTERVAL_MS = 1100;
const REQUEST_TIMEOUT_MS = 8000;
const MAX_CACHE_ENTRIES = 50;
const MAX_ADDRESS_LENGTH = 500;
const REVERSE_GEOCODE_ZOOM = '18';

export const BROAD_AREA_MAP_ZOOM = 16;
export const LOCALITY_MAP_ZOOM = 17;
export const STREET_MAP_ZOOM = 18;

const BUILDING_ADDRESS_TYPES = new Set([
  'house',
  'building',
  'amenity',
  'shop',
  'office',
  'tourism',
  'leisure',
  'craft',
  'healthcare',
  'place_of_worship',
  'apartment',
  'apartments',
  'residential_unit',
  'commercial',
  'retail',
  'industrial',
  'warehouse',
  'school',
  'college',
  'university',
  'hospital',
  'hotel',
  'restaurant',
  'cafe',
  'bank',
  'pharmacy',
]);

const STREET_ADDRESS_TYPES = new Set([
  'road',
  'street',
  'pedestrian',
  'footway',
  'path',
  'cycleway',
  'living_street',
  'residential',
  'secondary',
  'primary',
  'tertiary',
  'unclassified',
  'service',
  'trunk',
  'motorway',
  'highway',
  'alley',
  'lane',
]);

const LOCALITY_ADDRESS_TYPES = new Set([
  'neighbourhood',
  'suburb',
  'quarter',
  'city_block',
  'hamlet',
  'isolated_dwelling',
  'locality',
  'village',
  'borough',
  'district',
  'city_district',
  'town',
]);

const HOUSE_OR_BLOCK_PATTERN =
  /\b(block|blk|flat|house|h\.?\s*no\.?|plot|floor|flr|apt|apartment|unit|room|shop|gali\s*no\.?|lane\s*no\.?|ward\s*no\.?)\b/i;
const SECTOR_QUALIFIER_PATTERN = /\b(sector|sec|phase|pocket|pkt)\s*[-.]?\s*[a-z0-9]+/i;
const ROAD_NAME_PATTERN = /\b(road|rd|marg|street|st|lane|avenue|ave|highway|hwy|drive|dr|way)\b/i;
const PINCODE_PATTERN = /^\d{5,6}$/;

let lastRequestAt = 0;
let requestChain = Promise.resolve();
const searchCache = new Map();
const reverseCache = new Map();

export function getGeocodingBaseUrl() {
  const configured = import.meta.env.VITE_GEOCODING_BASE_URL;
  if (typeof configured === 'string' && configured.trim()) {
    return configured.trim().replace(/\/+$/, '');
  }
  return DEFAULT_GEOCODING_BASE_URL;
}

export function formatCoordinates(latitude, longitude, decimals = 6) {
  if (!isValidCoordinates(latitude, longitude)) {
    return '';
  }
  return `${latitude.toFixed(decimals)}, ${longitude.toFixed(decimals)}`;
}

function createAbortError() {
  const err = new Error('The request was aborted.');
  err.name = 'AbortError';
  return err;
}

function setCacheEntry(cache, key, value) {
  if (cache.has(key)) {
    cache.delete(key);
  } else if (cache.size >= MAX_CACHE_ENTRIES) {
    const oldestKey = cache.keys().next().value;
    cache.delete(oldestKey);
  }
  cache.set(key, value);
}

function sleepWithAbort(ms, signal) {
  if (ms <= 0) {
    return Promise.resolve();
  }
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(createAbortError());
      return;
    }
    const timer = setTimeout(() => {
      signal?.removeEventListener('abort', onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      signal?.removeEventListener('abort', onAbort);
      reject(createAbortError());
    };
    signal?.addEventListener('abort', onAbort, { once: true });
  });
}

function scheduleRateLimited(task, signal) {
  const run = async () => {
    if (signal?.aborted) {
      throw createAbortError();
    }
    const waitMs = Math.max(0, lastRequestAt + MIN_REQUEST_INTERVAL_MS - Date.now());
    if (waitMs > 0) {
      await sleepWithAbort(waitMs, signal);
    }
    if (signal?.aborted) {
      throw createAbortError();
    }
    lastRequestAt = Date.now();
    return task();
  };

  // Serialize requests so concurrent callers respect Nominatim's 1 req/sec policy.
  const next = requestChain.then(run, run);
  requestChain = next.catch(() => {});
  return next;
}

async function fetchJsonWithTimeout(url, externalSignal) {
  const controller = new AbortController();
  let timedOut = false;

  const onExternalAbort = () => controller.abort();
  if (externalSignal) {
    if (externalSignal.aborted) {
      throw createAbortError();
    }
    externalSignal.addEventListener('abort', onExternalAbort, { once: true });
  }

  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, REQUEST_TIMEOUT_MS);

  try {
    // Use fetch directly (never apiClient) so the user's JWT is never sent to third-party services.
    const response = await fetch(url, {
      method: 'GET',
      headers: {
        Accept: 'application/json',
      },
      signal: controller.signal,
    });

    if (response.status === 429) {
      throw new Error('Address lookup is temporarily rate-limited. Please wait a moment and try again.');
    }
    if (!response.ok) {
      throw new Error(`Address lookup failed (HTTP ${response.status}). Please try again.`);
    }
    return await response.json();
  } catch (err) {
    if (externalSignal?.aborted) {
      throw createAbortError();
    }
    if (timedOut) {
      throw new Error('Address lookup timed out. Please try again or pick a point on the map.');
    }
    if (err?.name === 'AbortError') {
      throw err;
    }
    if (err instanceof TypeError) {
      throw new Error(
        'Network error while reaching the address service. Please check your connection and try again.'
      );
    }
    if (err instanceof Error && err.message) {
      throw err;
    }
    throw new Error('Unable to reach the address search service. Please check your connection.');
  } finally {
    clearTimeout(timer);
    externalSignal?.removeEventListener('abort', onExternalAbort);
  }
}

function normalizeDisplayName(rawName) {
  if (typeof rawName !== 'string') {
    return '';
  }
  return rawName.trim().slice(0, MAX_ADDRESS_LENGTH);
}

function getNormalizedAddressSegments(address) {
  if (typeof address !== 'string') {
    return new Set();
  }
  const normalized = address.trim();
  if (!normalized) {
    return new Set();
  }
  return new Set(
    normalized
      .split(',')
      .map((part) => part.trim().toLowerCase().replace(/\s+/g, ' '))
      .filter(Boolean)
  );
}

/**
 * Returns true when every normalized non-pincode comma-separated segment of
 * geocodedAddress is already present in userAddress and userAddress has strictly
 * more non-pincode segments (so omitting a postcode never discards house/block details).
 */
export function isLessSpecificAddress(geocodedAddress, userAddress) {
  const filterNonPincode = (segments) =>
    new Set([...segments].filter((segment) => !PINCODE_PATTERN.test(segment)));
  const geocodedSegments = filterNonPincode(getNormalizedAddressSegments(geocodedAddress));
  const userSegments = filterNonPincode(getNormalizedAddressSegments(userAddress));
  if (geocodedSegments.size === 0 || userSegments.size <= geocodedSegments.size) {
    return false;
  }
  for (const segment of geocodedSegments) {
    if (!userSegments.has(segment)) {
      return false;
    }
  }
  return true;
}

/**
 * Preserves the user's searched address when the geocoded result for the same
 * search location is strictly less specific. Never invents address details.
 */
export function resolvePreferredAddress(userAddress, geocodedAddress) {
  const rawUser = typeof userAddress === 'string' ? userAddress.trim() : '';
  const rawGeocoded = typeof geocodedAddress === 'string' ? geocodedAddress.trim() : '';
  if (!rawGeocoded) {
    return { address: normalizeDisplayName(rawUser), preservedUserAddress: Boolean(rawUser) };
  }
  if (!rawUser) {
    return { address: normalizeDisplayName(rawGeocoded), preservedUserAddress: false };
  }
  if (isLessSpecificAddress(rawGeocoded, rawUser)) {
    return { address: normalizeDisplayName(rawUser), preservedUserAddress: true };
  }
  return { address: normalizeDisplayName(rawGeocoded), preservedUserAddress: false };
}

function normalizeBoundingBox(rawBox) {
  if (!Array.isArray(rawBox) || rawBox.length !== 4) {
    return null;
  }
  const nums = rawBox.map((val) => Number(val));
  if (nums.some((n) => !Number.isFinite(n))) {
    return null;
  }
  return nums;
}

function normalizeAddressDetails(rawAddress) {
  if (!rawAddress || typeof rawAddress !== 'object' || Array.isArray(rawAddress)) {
    return null;
  }
  return { ...rawAddress };
}

function normalizeTypeToken(value) {
  return typeof value === 'string' ? value.trim().toLowerCase() : '';
}

function firstNonEmpty(...values) {
  for (const val of values) {
    if (typeof val === 'string' && val.trim()) {
      return val.trim();
    }
  }
  return null;
}

/**
 * Extracts explicit address breakdown fields strictly from what the customer typed
 * and/or Nominatim returned. Never invents missing house, block, sector, street, city, or postcode.
 */
export function parseAddressBreakdown(addressText, geocodedResult) {
  const text = typeof addressText === 'string' ? addressText.trim() : '';
  const parts = text
    ? text
        .split(',')
        .map((p) => p.trim())
        .filter(Boolean)
    : [];
  const geo = getAddressHierarchy(geocodedResult);

  const findToken = (pattern) => parts.find((p) => pattern.test(p)) || null;

  const typedHouse = findToken(/\b(house|h\.?\s*no\.?|flat|apt|apartment|unit|plot)\s*[-.#:]?\s*\w+/i);
  const typedBlock = findToken(/\b(block|blk)\b/i);
  const typedSector = findToken(/\b(sector|sec|pocket|pkt|phase)\s*[-.]?\s*[a-z0-9]+/i);
  const typedPostcode = parts.find((p) => PINCODE_PATTERN.test(p)) || null;

  const breakdown = {
    house: firstNonEmpty(typedHouse, geo?.houseOrBuilding),
    block: typedBlock,
    sector: typedSector,
    street: geo?.street || null,
    locality: geo?.locality || null,
    city: geo?.city || null,
    district: geo?.district || null,
    state: geo?.state || null,
    postcode: firstNonEmpty(typedPostcode, geo?.postcode),
  };

  return Object.values(breakdown).some(Boolean) ? breakdown : null;
}

/**
 * Extracts only provider-supplied address hierarchy fields (never invents missing values).
 */
export function getAddressHierarchy(result) {
  const addr = result?.address;
  if (!addr || typeof addr !== 'object') {
    return null;
  }
  const houseNumber = firstNonEmpty(addr.house_number);
  const building = firstNonEmpty(addr.building, addr.house_name, addr.amenity, addr.shop, addr.office);
  const houseOrBuilding =
    houseNumber && building && !building.toLowerCase().includes(houseNumber.toLowerCase())
      ? `${houseNumber}, ${building}`
      : firstNonEmpty(houseNumber, building);
  const street = firstNonEmpty(addr.road, addr.street, addr.pedestrian, addr.residential, addr.footway);
  const locality = firstNonEmpty(
    addr.neighbourhood,
    addr.suburb,
    addr.locality,
    addr.quarter,
    addr.city_block,
    addr.hamlet
  );
  const city = firstNonEmpty(addr.city, addr.town, addr.village, addr.municipality);
  const district = firstNonEmpty(addr.state_district, addr.district, addr.county);
  const state = firstNonEmpty(addr.state);
  const postcode = firstNonEmpty(addr.postcode);
  const country = firstNonEmpty(addr.country);

  const hierarchy = {
    houseOrBuilding,
    street,
    locality,
    city,
    district,
    state,
    postcode,
    country,
  };
  return Object.values(hierarchy).some(Boolean) ? hierarchy : null;
}

/**
 * Builds the most detailed address string strictly from Nominatim's returned fields
 * without inventing missing house numbers, streets, districts, or postcodes.
 */
export function formatStructuredAddress(address, fallbackDisplayName = '') {
  const hierarchy = getAddressHierarchy({ address });
  const fallback = normalizeDisplayName(fallbackDisplayName);
  if (!hierarchy) {
    return fallback;
  }

  const orderedParts = [
    hierarchy.houseOrBuilding,
    hierarchy.street,
    hierarchy.locality,
    hierarchy.city,
    hierarchy.district,
    hierarchy.state,
    hierarchy.postcode,
    hierarchy.country,
  ].filter(Boolean);

  const seen = new Set();
  const deduped = [];
  for (const part of orderedParts) {
    const key = part.trim().toLowerCase().replace(/\s+/g, ' ');
    if (key && !seen.has(key)) {
      seen.add(key);
      deduped.push(part.trim());
    }
  }

  const structured = normalizeDisplayName(deduped.join(', '));
  if (!structured) {
    return fallback;
  }
  if (!fallback) {
    return structured;
  }

  const structuredSegments = getNormalizedAddressSegments(structured);
  const fallbackSegments = getNormalizedAddressSegments(fallback);
  return fallbackSegments.size > structuredSegments.size ? fallback : structured;
}

/**
 * Classifies a Nominatim result as 'building', 'street', or 'area' strictly from
 * provider-reported metadata without inventing missing address precision.
 */
export function getMatchPrecision(result) {
  const addresstype = normalizeTypeToken(result?.addresstype);
  const type = normalizeTypeToken(result?.type);
  const category = normalizeTypeToken(result?.class || result?.category);
  const hierarchy = getAddressHierarchy(result);
  const hasHouseNumber =
    typeof result?.address?.house_number === 'string' &&
    result.address.house_number.trim().length > 0;
  const hasNamedStreet = Boolean(hierarchy?.street);
  const hasFeatureName = typeof result?.name === 'string' && result.name.trim().length > 0;

  if (
    hasHouseNumber ||
    BUILDING_ADDRESS_TYPES.has(addresstype) ||
    BUILDING_ADDRESS_TYPES.has(type) ||
    category === 'building' ||
    category === 'amenity' ||
    category === 'shop'
  ) {
    return 'building';
  }
  // An unnamed highway/residential stub whose address only has city/state/postcode is NOT a street match.
  if (
    hasNamedStreet ||
    ((STREET_ADDRESS_TYPES.has(addresstype) ||
      STREET_ADDRESS_TYPES.has(type) ||
      category === 'highway') &&
      (!result?.address || hasFeatureName))
  ) {
    return 'street';
  }
  return 'area';
}

export function getMatchLabel(result) {
  const precision = getMatchPrecision(result);
  if (precision === 'building') return 'Building';
  if (precision === 'street') return 'Street';
  return 'Approximate Area';
}

export function getReverseMatchLabel(result) {
  const precision = getMatchPrecision(result);
  if (precision === 'building') return 'Building';
  if (precision === 'street') return 'Street';
  return 'Approximate Location';
}

/**
 * Maps match precision to a street-level zoom: 18 (building/street), 17 (locality/suburb),
 * or 16 (broader city/postcode/administrative area).
 */
export function getPrecisionZoom(result) {
  const precision = getMatchPrecision(result);
  if (precision === 'building' || precision === 'street') {
    return STREET_MAP_ZOOM;
  }
  const addresstype = normalizeTypeToken(result?.addresstype);
  const type = normalizeTypeToken(result?.type);
  if (LOCALITY_ADDRESS_TYPES.has(addresstype) || LOCALITY_ADDRESS_TYPES.has(type)) {
    return LOCALITY_MAP_ZOOM;
  }
  return BROAD_AREA_MAP_ZOOM;
}

export function isApproximateLocation(result) {
  return getMatchPrecision(result) === 'area';
}

/**
 * Builds a single broader locality fallback query by removing likely unmapped
 * house, flat, block, or plot tokens while keeping pincodes and locality parts.
 * Returns null when no safe fallback query exists.
 */
export function buildFallbackQuery(query) {
  if (typeof query !== 'string') {
    return null;
  }
  const parts = query
    .split(',')
    .map((part) => part.trim())
    .filter(Boolean);
  if (parts.length < 2) {
    return null;
  }

  const kept = parts.filter((part) => {
    if (PINCODE_PATTERN.test(part)) {
      return true;
    }
    if (HOUSE_OR_BLOCK_PATTERN.test(part)) {
      return false;
    }
    // Strip standalone short house/plot codes like "G-219", "12/4", or "A14".
    if (/^[a-z]?\s*[-/]?\s*\d+([-/]\d+)*[a-z]?$/i.test(part)) {
      return false;
    }
    return true;
  });

  if (kept.length === 0 || kept.length === parts.length) {
    return null;
  }
  const fallback = kept.join(', ');
  return fallback.length >= 3 && fallback.toLowerCase() !== query.trim().toLowerCase()
    ? fallback
    : null;
}

/**
 * Extracts explicit sector/phase/pocket qualifiers (e.g. "Sector 23", "Pocket G") from a query.
 */
export function extractAreaQualifiers(query) {
  if (typeof query !== 'string') {
    return [];
  }
  return query
    .split(',')
    .map((part) => part.trim())
    .filter((part) => SECTOR_QUALIFIER_PATTERN.test(part));
}

/**
 * Builds a general named-road fallback query ("<locality> Road, <city>, <state>, <country>")
 * when a locality fallback drops an explicit qualifier like "Sector 23" and returns only
 * a broad locality centroid. Never uses hardcoded city names or coordinates.
 */
export function buildRoadFallbackQuery(query) {
  if (typeof query !== 'string') {
    return null;
  }
  const parts = query
    .split(',')
    .map((part) => part.trim())
    .filter(Boolean);
  if (parts.length < 3) {
    return null;
  }

  const remaining = parts.filter((part) => {
    if (PINCODE_PATTERN.test(part)) {
      return false;
    }
    if (HOUSE_OR_BLOCK_PATTERN.test(part)) {
      return false;
    }
    if (SECTOR_QUALIFIER_PATTERN.test(part)) {
      return false;
    }
    if (/^[a-z]?\s*[-/]?\s*\d+([-/]\d+)*[a-z]?$/i.test(part)) {
      return false;
    }
    return true;
  });

  if (remaining.length < 2) {
    return null;
  }
  const [locality, ...context] = remaining;
  if (!locality || locality.length < 3 || ROAD_NAME_PATTERN.test(locality)) {
    return null;
  }
  return `${locality} Road, ${context.join(', ')}`;
}

function itemMatchesQualifiers(item, qualifiers) {
  if (!qualifiers || qualifiers.length === 0) {
    return true;
  }
  const hay = (item?.displayName || '').toLowerCase();
  return qualifiers.some((q) => hay.includes(q.toLowerCase()));
}

function rankSearchResults(results, qualifiers) {
  return [...results].sort((a, b) => {
    const score = (item) => {
      let s = 0;
      const precision = getMatchPrecision(item);
      if (precision === 'building') s += 40;
      else if (precision === 'street') s += 30;
      if (qualifiers.length > 0 && itemMatchesQualifiers(item, qualifiers)) {
        s += 20;
      } else if (qualifiers.length > 0 && precision === 'area') {
        s -= 20;
      }
      return s;
    };
    return score(b) - score(a);
  });
}

function normalizeSearchItems(data, { isFallback = false, fallbackQuery = null } = {}) {
  if (!Array.isArray(data)) {
    return [];
  }
  return data
    .map((item, idx) => {
      const latitude = Number(item?.lat);
      const longitude = Number(item?.lon);
      const displayName = normalizeDisplayName(item?.display_name);
      if (!isValidCoordinates(latitude, longitude) || !displayName) {
        return null;
      }
      const normalized = {
        id: item?.place_id != null ? String(item.place_id) : `${latitude},${longitude}-${idx}`,
        displayName,
        latitude,
        longitude,
        name: typeof item?.name === 'string' ? item.name.trim() : '',
        type: normalizeTypeToken(item?.type),
        addresstype: normalizeTypeToken(item?.addresstype || item?.type),
        category: normalizeTypeToken(item?.category || item?.class),
        address: normalizeAddressDetails(item?.address),
        boundingbox: normalizeBoundingBox(item?.boundingbox),
      };
      if (isFallback) {
        normalized.isFallback = true;
        normalized.fallbackQuery = fallbackQuery;
      }
      return normalized;
    })
    .filter(Boolean);
}

/**
 * Searches addresses, localities, landmarks, streets, or pincodes via OpenStreetMap Nominatim.
 * When a full address yields no results, performs a rate-limited locality fallback and, if that
 * drops an explicit sector/phase/pocket qualifier in favor of a broad locality node, checks for
 * a verified named road in that same locality (never hardcoding coordinates or inventing names).
 */
export async function searchAddresses(query, { signal } = {}) {
  const trimmed = typeof query === 'string' ? query.trim() : '';
  if (trimmed.length < 3) {
    return [];
  }

  const cacheKey = trimmed.toLowerCase();
  if (searchCache.has(cacheKey)) {
    return searchCache.get(cacheKey);
  }

  const runSearch = async (searchText, fallbackMeta) => {
    const params = new URLSearchParams({
      q: searchText,
      format: 'jsonv2',
      addressdetails: '1',
      limit: '5',
    });
    const url = `${getGeocodingBaseUrl()}/search?${params.toString()}`;
    const data = await scheduleRateLimited(() => fetchJsonWithTimeout(url, signal), signal);
    return normalizeSearchItems(data, fallbackMeta);
  };

  const qualifiers = extractAreaQualifiers(trimmed);
  let results = await runSearch(trimmed);

  if (results.length === 0) {
    const fallbackQuery = buildFallbackQuery(trimmed);
    if (fallbackQuery) {
      const fallbackCacheKey = fallbackQuery.toLowerCase();
      if (searchCache.has(fallbackCacheKey)) {
        results = searchCache
          .get(fallbackCacheKey)
          .map((item) => ({ ...item, isFallback: true, fallbackQuery }));
      } else {
        results = await runSearch(fallbackQuery, { isFallback: true, fallbackQuery });
      }
    }

    // If the locality fallback returned only broad area results missing an explicit qualifier
    // (e.g. "Sector 23"), query for a verified named road in that locality so we don't blindly
    // steer users to a misplaced locality centroid.
    const onlyUnmatchedArea =
      results.length > 0 &&
      qualifiers.length > 0 &&
      results.every((item) => isApproximateLocation(item) && !itemMatchesQualifiers(item, qualifiers));

    if (onlyUnmatchedArea) {
      const roadQuery = buildRoadFallbackQuery(trimmed);
      if (roadQuery) {
        const roadCacheKey = roadQuery.toLowerCase();
        const roadResults = searchCache.has(roadCacheKey)
          ? searchCache.get(roadCacheKey).map((item) => ({
              ...item,
              isFallback: true,
              fallbackQuery: roadQuery,
            }))
          : await runSearch(roadQuery, { isFallback: true, fallbackQuery: roadQuery });

        const namedRoadResults = roadResults.filter(
          (item) => getMatchPrecision(item) === 'street' || getMatchPrecision(item) === 'building'
        );
        if (namedRoadResults.length > 0) {
          // Prefer verified named-road results over the coarse unmatched locality node.
          results = namedRoadResults;
        }
      }
    }
  }

  results = rankSearchResults(results, qualifiers);
  setCacheEntry(searchCache, cacheKey, results);
  return results;
}

/**
 * Reverse-geocodes coordinates into a human-readable street/building address via OpenStreetMap Nominatim.
 * Requests zoom=18 with addressdetails=1; returns null if no address is resolved.
 */
export async function reverseGeocode(latitude, longitude, { signal } = {}) {
  if (!isValidCoordinates(latitude, longitude)) {
    return null;
  }

  const cacheKey = `${latitude.toFixed(5)},${longitude.toFixed(5)}`;
  if (reverseCache.has(cacheKey)) {
    return reverseCache.get(cacheKey);
  }

  const params = new URLSearchParams({
    lat: String(latitude),
    lon: String(longitude),
    zoom: REVERSE_GEOCODE_ZOOM,
    format: 'jsonv2',
    addressdetails: '1',
  });
  const url = `${getGeocodingBaseUrl()}/reverse?${params.toString()}`;

  const data = await scheduleRateLimited(() => fetchJsonWithTimeout(url, signal), signal);
  const rawDisplayName = normalizeDisplayName(data?.display_name);
  const address = normalizeAddressDetails(data?.address);
  const displayName = formatStructuredAddress(address, rawDisplayName);
  if (!displayName) {
    return null;
  }

  const result = {
    displayName,
    latitude,
    longitude,
    name: typeof data?.name === 'string' ? data.name.trim() : '',
    type: normalizeTypeToken(data?.type),
    addresstype: normalizeTypeToken(data?.addresstype || data?.type),
    category: normalizeTypeToken(data?.category || data?.class),
    address,
    boundingbox: normalizeBoundingBox(data?.boundingbox),
  };
  setCacheEntry(reverseCache, cacheKey, result);
  return result;
}

/**
 * Clears in-memory geocoding caches and rate-limit state (intended for tests).
 */
export function resetGeocodingClient() {
  lastRequestAt = 0;
  requestChain = Promise.resolve();
  searchCache.clear();
  reverseCache.clear();
}
