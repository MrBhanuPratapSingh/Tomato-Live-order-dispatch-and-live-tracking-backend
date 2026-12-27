import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  BROAD_AREA_MAP_ZOOM,
  LOCALITY_MAP_ZOOM,
  STREET_MAP_ZOOM,
  buildFallbackQuery,
  buildRoadFallbackQuery,
  extractAreaQualifiers,
  formatCoordinates,
  formatStructuredAddress,
  getAddressHierarchy,
  getMatchLabel,
  getMatchPrecision,
  getPrecisionZoom,
  getReverseMatchLabel,
  isApproximateLocation,
  isLessSpecificAddress,
  parseAddressBreakdown,
  resetGeocodingClient,
  resolvePreferredAddress,
  reverseGeocode,
  searchAddresses,
} from './geocoding.js';

describe('geocoding utility', () => {
  beforeEach(() => {
    resetGeocodingClient();
    vi.restoreAllMocks();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('returns normalized results and filters out invalid coordinates', async () => {
    const mockFetch = vi.fn().mockResolvedValue({
      ok: true,
      status: 200,
      json: async () => [
        {
          place_id: 101,
          display_name: 'Connaught Place, New Delhi, India',
          lat: '28.6315',
          lon: '77.2167',
          type: 'suburb',
          addresstype: 'suburb',
          class: 'place',
          address: { suburb: 'Connaught Place', city: 'New Delhi', country: 'India' },
          boundingbox: ['28.62', '28.64', '77.20', '77.23'],
        },
        {
          place_id: 102,
          display_name: 'Invalid Latitude Place',
          lat: '120.0',
          lon: '77.2',
        },
        {
          place_id: 103,
          display_name: '',
          lat: '28.6',
          lon: '77.2',
        },
      ],
    });
    vi.stubGlobal('fetch', mockFetch);

    const results = await searchAddresses('Connaught Place');

    expect(results).toEqual([
      {
        id: '101',
        displayName: 'Connaught Place, New Delhi, India',
        latitude: 28.6315,
        longitude: 77.2167,
        name: '',
        type: 'suburb',
        addresstype: 'suburb',
        category: 'place',
        address: { suburb: 'Connaught Place', city: 'New Delhi', country: 'India' },
        boundingbox: [28.62, 28.64, 77.2, 77.23],
      },
    ]);

    expect(mockFetch).toHaveBeenCalledTimes(1);
    const [calledUrl, calledOptions] = mockFetch.mock.calls[0];
    expect(calledUrl).toContain('/search?');
    expect(calledUrl).toContain('q=Connaught+Place');
    expect(calledOptions.headers).not.toHaveProperty('Authorization');
  });

  it('caches repeated searches without re-fetching', async () => {
    const mockFetch = vi.fn().mockResolvedValue({
      ok: true,
      status: 200,
      json: async () => [
        {
          place_id: 201,
          display_name: 'Indiranagar, Bengaluru',
          lat: '12.9784',
          lon: '77.6408',
        },
      ],
    });
    vi.stubGlobal('fetch', mockFetch);

    const first = await searchAddresses('Indiranagar');
    const second = await searchAddresses('indiranagar');

    expect(first).toEqual(second);
    expect(mockFetch).toHaveBeenCalledTimes(1);
  });

  it('skips network request for queries shorter than 3 characters', async () => {
    const mockFetch = vi.fn();
    vi.stubGlobal('fetch', mockFetch);

    expect(await searchAddresses('ab')).toEqual([]);
    expect(mockFetch).not.toHaveBeenCalled();
  });

  it('reverse-geocodes coordinates with zoom=18, preserves metadata, and returns null when display_name is absent', async () => {
    const mockFetch = vi.fn().mockResolvedValueOnce({
      ok: true,
      status: 200,
      json: async () => ({
        display_name: 'MG Road, Bengaluru',
        type: 'road',
        addresstype: 'road',
        class: 'highway',
        address: { road: 'MG Road', city: 'Bengaluru' },
        boundingbox: ['12.97', '12.98', '77.60', '77.61'],
      }),
    });
    vi.stubGlobal('fetch', mockFetch);

    const result = await reverseGeocode(12.9756, 77.6066);
    expect(mockFetch.mock.calls[0][0]).toContain('zoom=18');
    expect(mockFetch.mock.calls[0][0]).toContain('addressdetails=1');
    expect(result).toEqual({
      displayName: 'MG Road, Bengaluru',
      latitude: 12.9756,
      longitude: 77.6066,
      name: '',
      type: 'road',
      addresstype: 'road',
      category: 'highway',
      address: { road: 'MG Road', city: 'Bengaluru' },
      boundingbox: [12.97, 12.98, 77.6, 77.61],
    });

    resetGeocodingClient();
    mockFetch.mockResolvedValueOnce({
      ok: true,
      status: 200,
      json: async () => ({}),
    });
    expect(await reverseGeocode(12.9756, 77.6066)).toBeNull();
  });

  it('handles HTTP 429 and non-OK responses with clear errors', async () => {
    const mockFetch = vi.fn().mockResolvedValueOnce({
      ok: false,
      status: 429,
      json: async () => ({}),
    });
    vi.stubGlobal('fetch', mockFetch);

    await expect(searchAddresses('Bandra')).rejects.toThrow(/rate-limited/i);

    resetGeocodingClient();
    mockFetch.mockResolvedValueOnce({
      ok: false,
      status: 503,
      json: async () => ({}),
    });

    await expect(searchAddresses('Powai')).rejects.toThrow(/HTTP 503/);
  });

  it('formats valid coordinates cleanly and returns empty string for invalid values', () => {
    expect(formatCoordinates(28.6315, 77.2167)).toBe('28.631500, 77.216700');
    expect(formatCoordinates(NaN, 77)).toBe('');
    expect(formatCoordinates(null, null)).toBe('');
  });

  it('detects when a geocoded result is strictly less specific than the user address', () => {
    const userAddress = 'Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India, Block G 219';
    const coarseResult = 'Ghaziabad, Uttar Pradesh, 201001, India';

    expect(isLessSpecificAddress(coarseResult, userAddress)).toBe(true);
    // Order-independent comparison for normalized comma-separated parts.
    expect(isLessSpecificAddress('201001, ghaziabad, Uttar Pradesh, india', userAddress)).toBe(true);
    // More-specific geocoded result should NOT be treated as less specific.
    expect(
      isLessSpecificAddress('Connaught Place, New Delhi, 110001, India', 'Connaught Place')
    ).toBe(false);
    // Different locality should NOT be treated as less specific.
    expect(
      isLessSpecificAddress('Indiranagar, Bengaluru, Karnataka, 560038, India', userAddress)
    ).toBe(false);
    // Empty inputs safely return false.
    expect(isLessSpecificAddress('', userAddress)).toBe(false);
    expect(isLessSpecificAddress(coarseResult, '')).toBe(false);
  });

  it('resolves preferred address without losing user-provided specifics or exceeding 500 chars', () => {
    const userAddress = 'Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India, Block G 219';
    const coarseResult = 'Ghaziabad, Uttar Pradesh, 201001, India';

    expect(resolvePreferredAddress(userAddress, coarseResult)).toEqual({
      address: userAddress,
      preservedUserAddress: true,
    });

    expect(resolvePreferredAddress('Connaught Place', 'Connaught Place, New Delhi, 110001')).toEqual(
      {
        address: 'Connaught Place, New Delhi, 110001',
        preservedUserAddress: false,
      }
    );

    expect(
      resolvePreferredAddress(
        userAddress,
        'Indiranagar, Bengaluru, Karnataka, 560038, India'
      )
    ).toEqual({
      address: 'Indiranagar, Bengaluru, Karnataka, 560038, India',
      preservedUserAddress: false,
    });

    const longAddress = `Block G 219, ${'A'.repeat(520)}, Ghaziabad, Uttar Pradesh, 201001, India`;
    const resolved = resolvePreferredAddress(longAddress, coarseResult);
    expect(resolved.preservedUserAddress).toBe(true);
    expect(resolved.address.length).toBe(500);

    // Preserves exact house/block/sector details even when Nominatim injects a postcode the user omitted.
    const exactUserAddress =
      'House 291, G Block, Sector 23, Sanjay Nagar, Ghaziabad, Uttar Pradesh, India';
    expect(isLessSpecificAddress(coarseResult, exactUserAddress)).toBe(true);
    expect(resolvePreferredAddress(exactUserAddress, coarseResult)).toEqual({
      address: exactUserAddress,
      preservedUserAddress: true,
    });
  });

  it('classifies match precision, labels, and street-level zoom levels accurately', () => {
    const building = { addresstype: 'house', address: { house_number: '219' } };
    const street = { addresstype: 'road', category: 'highway' };
    const locality = { addresstype: 'suburb', category: 'place' };
    const broadCity = { addresstype: 'city', category: 'boundary' };

    expect(getMatchPrecision(building)).toBe('building');
    expect(getMatchLabel(building)).toBe('Building');
    expect(getPrecisionZoom(building)).toBe(STREET_MAP_ZOOM);
    expect(isApproximateLocation(building)).toBe(false);

    expect(getMatchPrecision(street)).toBe('street');
    expect(getMatchLabel(street)).toBe('Street');
    expect(getPrecisionZoom(street)).toBe(STREET_MAP_ZOOM);
    expect(isApproximateLocation(street)).toBe(false);

    expect(getMatchPrecision(locality)).toBe('area');
    expect(getMatchLabel(locality)).toBe('Approximate Area');
    expect(getPrecisionZoom(locality)).toBe(LOCALITY_MAP_ZOOM);
    expect(isApproximateLocation(locality)).toBe(true);

    expect(getMatchPrecision(broadCity)).toBe('area');
    expect(getMatchLabel(broadCity)).toBe('Approximate Area');
    expect(getPrecisionZoom(broadCity)).toBe(BROAD_AREA_MAP_ZOOM);
    expect(isApproximateLocation(broadCity)).toBe(true);
  });

  it('builds a single locality fallback query and executes at most one fallback fetch', async () => {
    expect(
      buildFallbackQuery('Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India, Block G 219')
    ).toBe('Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India');
    expect(buildFallbackQuery('G-219, Sanjay Nagar, Ghaziabad, 201001')).toBe(
      'Sanjay Nagar, Ghaziabad, 201001'
    );
    expect(buildFallbackQuery('Ghaziabad')).toBeNull();

    vi.useFakeTimers();
    try {
      const mockFetch = vi
        .fn()
        .mockResolvedValueOnce({
          ok: true,
          status: 200,
          json: async () => [],
        })
        .mockResolvedValueOnce({
          ok: true,
          status: 200,
          json: async () => [
            {
              place_id: 301,
              display_name: 'Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India',
              lat: '28.6987',
              lon: '77.4545',
              addresstype: 'suburb',
              type: 'suburb',
              class: 'place',
            },
          ],
        });
      vi.stubGlobal('fetch', mockFetch);

      const promise = searchAddresses(
        'Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India, Block G 219'
      );
      await vi.runAllTimersAsync();
      const results = await promise;

      expect(mockFetch).toHaveBeenCalledTimes(2);
      expect(mockFetch.mock.calls[1][0]).toContain(
        'q=Sanjay+Nagar%2C+Ghaziabad%2C+Uttar+Pradesh%2C+201001%2C+India'
      );
      expect(results).toHaveLength(1);
      expect(results[0]).toMatchObject({
        id: '301',
        isFallback: true,
        fallbackQuery: 'Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India',
        addresstype: 'suburb',
      });
    } finally {
      vi.useRealTimers();
    }
  });

  it('extracts and formats structured address hierarchy without inventing missing fields or duplicating city/district', () => {
    const detailed = {
      house_number: '219',
      road: 'Main Road',
      suburb: 'Sanjay Nagar',
      city: 'Ghaziabad',
      state_district: 'Ghaziabad',
      state: 'Uttar Pradesh',
      postcode: '201001',
      country: 'India',
    };
    expect(getAddressHierarchy({ address: detailed })).toEqual({
      houseOrBuilding: '219',
      street: 'Main Road',
      locality: 'Sanjay Nagar',
      city: 'Ghaziabad',
      district: 'Ghaziabad',
      state: 'Uttar Pradesh',
      postcode: '201001',
      country: 'India',
    });
    expect(formatStructuredAddress(detailed, 'Ghaziabad, Uttar Pradesh, 201001, India')).toBe(
      '219, Main Road, Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India'
    );

    const sparse = {
      city: 'Ghaziabad',
      state_district: 'Ghaziabad',
      state: 'Uttar Pradesh',
      postcode: '201001',
      country: 'India',
    };
    expect(getAddressHierarchy({ address: sparse })).toEqual({
      houseOrBuilding: null,
      street: null,
      locality: null,
      city: 'Ghaziabad',
      district: 'Ghaziabad',
      state: 'Uttar Pradesh',
      postcode: '201001',
      country: 'India',
    });
    expect(formatStructuredAddress(sparse, 'Ghaziabad, Uttar Pradesh, 201001, India')).toBe(
      'Ghaziabad, Uttar Pradesh, 201001, India'
    );
  });

  it('labels unnamed highway stubs without street/house data as Approximate Location', () => {
    const unnamedStub = {
      category: 'highway',
      type: 'residential',
      addresstype: 'residential',
      name: '',
      address: {
        city: 'Ghaziabad',
        state_district: 'Ghaziabad',
        state: 'Uttar Pradesh',
        postcode: '201001',
        country: 'India',
      },
    };
    expect(getMatchPrecision(unnamedStub)).toBe('area');
    expect(getReverseMatchLabel(unnamedStub)).toBe('Approximate Location');
    expect(isApproximateLocation(unnamedStub)).toBe(true);
  });

  it('rejects misplaced unmatched locality centroid and selects verified named road for House 291 G Block Sector 23', async () => {
    const exactQuery =
      'House 291, G Block, Sector 23, Sanjay Nagar, Ghaziabad, Uttar Pradesh, India';

    expect(extractAreaQualifiers(exactQuery)).toEqual(['Sector 23']);
    expect(buildRoadFallbackQuery(exactQuery)).toBe(
      'Sanjay Nagar Road, Ghaziabad, Uttar Pradesh, India'
    );

    vi.useFakeTimers();
    try {
      const mockFetch = vi
        .fn()
        // 1. Exact house/block query -> 0 results
        .mockResolvedValueOnce({
          ok: true,
          status: 200,
          json: async () => [],
        })
        // 2. Locality fallback -> misplaced Sanjay Nagar locality node (missing "Sector 23")
        .mockResolvedValueOnce({
          ok: true,
          status: 200,
          json: async () => [
            {
              place_id: 244133299,
              display_name: 'Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India',
              lat: '28.6313989',
              lon: '77.4709115',
              addresstype: 'locality',
              type: 'locality',
              class: 'place',
              address: {
                locality: 'Sanjay Nagar',
                city: 'Ghaziabad',
                state: 'Uttar Pradesh',
                postcode: '201001',
                country: 'India',
              },
            },
          ],
        })
        // 3. General road fallback -> verified Sanjay Nagar Main Road near real Sector 23
        .mockResolvedValueOnce({
          ok: true,
          status: 200,
          json: async () => [
            {
              place_id: 244267511,
              display_name: 'Sanjay Nagar Main Road, Ghaziabad, Uttar Pradesh, 201001, India',
              name: 'Sanjay Nagar Main Road',
              lat: '28.6901982',
              lon: '77.4525159',
              addresstype: 'residential',
              type: 'residential',
              class: 'highway',
              address: {
                road: 'Sanjay Nagar Main Road',
                city: 'Ghaziabad',
                state: 'Uttar Pradesh',
                postcode: '201001',
                country: 'India',
              },
            },
          ],
        });
      vi.stubGlobal('fetch', mockFetch);

      const promise = searchAddresses(exactQuery);
      await vi.runAllTimersAsync();
      const results = await promise;

      expect(mockFetch).toHaveBeenCalledTimes(3);
      expect(mockFetch.mock.calls[2][0]).toContain(
        'q=Sanjay+Nagar+Road%2C+Ghaziabad%2C+Uttar+Pradesh%2C+India'
      );
      expect(results).toHaveLength(1);
      // Must NOT return misplaced coordinates 28.6313989, 77.4709115.
      expect(results[0].latitude).toBeCloseTo(28.6901982, 5);
      expect(results[0].longitude).toBeCloseTo(77.4525159, 5);
      expect(results[0].latitude).not.toBeCloseTo(28.6314, 2);
      expect(results[0].longitude).not.toBeCloseTo(77.4709, 2);
      expect(results[0].isFallback).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });

  it('reports network failures clearly on reverse geocoding', async () => {
    const mockFetch = vi.fn().mockRejectedValueOnce(new TypeError('Failed to fetch'));
    vi.stubGlobal('fetch', mockFetch);

    await expect(reverseGeocode(28.6314, 77.4709)).rejects.toThrow(/network error/i);
  });

  it('parses house, block, sector, locality, city, and postcode without inventing missing fields', () => {
    const typed = 'House 291, G Block, Sector 23, Sanjay Nagar, Ghaziabad, Uttar Pradesh, India';
    const geo = {
      address: {
        road: 'Sanjay Nagar Main Road',
        city: 'Ghaziabad',
        state_district: 'Ghaziabad',
        state: 'Uttar Pradesh',
        postcode: '201001',
        country: 'India',
      },
    };
    expect(parseAddressBreakdown(typed, geo)).toEqual({
      house: 'House 291',
      block: 'G Block',
      sector: 'Sector 23',
      street: 'Sanjay Nagar Main Road',
      locality: null,
      city: 'Ghaziabad',
      district: 'Ghaziabad',
      state: 'Uttar Pradesh',
      postcode: '201001',
    });

    // Does not fabricate house/block/sector when absent.
    expect(parseAddressBreakdown('Ghaziabad, Uttar Pradesh, India', null)).toBeNull();
  });
});
