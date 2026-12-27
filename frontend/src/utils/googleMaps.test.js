import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  GOOGLE_BROAD_AREA_ZOOM,
  GOOGLE_LOCALITY_ZOOM,
  GOOGLE_STREET_ZOOM,
  getGoogleMapsApiKey,
  getGoogleMatchPrecision,
  normalizeGoogleAddressComponents,
  normalizeGoogleGeocoderResult,
  normalizeGooglePlaceResult,
} from './googleMaps.js';

describe('googleMaps helper utilities', () => {
  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it('returns empty string when VITE_GOOGLE_MAPS_API_KEY is unset or whitespace', () => {
    vi.stubEnv('VITE_GOOGLE_MAPS_API_KEY', '');
    expect(getGoogleMapsApiKey()).toBe('');
    vi.stubEnv('VITE_GOOGLE_MAPS_API_KEY', '   ');
    expect(getGoogleMapsApiKey()).toBe('');
  });

  it('normalizes both Geocoder (long_name) and Places API (New) (longText) address components without inventing fields', () => {
    const geocoderComponents = [
      { long_name: '291', types: ['street_number'] },
      { long_name: 'Sanjay Nagar Main Road', types: ['route'] },
      { long_name: 'Sector 23', types: ['sublocality_level_1', 'sublocality'] },
      { long_name: 'Ghaziabad', types: ['locality'] },
      { long_name: 'Ghaziabad', types: ['administrative_area_level_2'] },
      { long_name: 'Uttar Pradesh', types: ['administrative_area_level_1'] },
      { long_name: '201002', types: ['postal_code'] },
      { long_name: 'India', types: ['country'] },
    ];
    expect(normalizeGoogleAddressComponents(geocoderComponents)).toEqual({
      house_number: '291',
      road: 'Sanjay Nagar Main Road',
      suburb: 'Sector 23',
      city: 'Ghaziabad',
      state_district: 'Ghaziabad',
      state: 'Uttar Pradesh',
      postcode: '201002',
      country: 'India',
    });

    const placesNewComponents = [
      { longText: 'Block G', types: ['premise'] },
      { longText: 'Ghaziabad', types: ['locality'] },
      { longText: 'India', types: ['country'] },
    ];
    expect(normalizeGoogleAddressComponents(placesNewComponents)).toEqual({
      building: 'Block G',
      city: 'Ghaziabad',
      country: 'India',
    });

    expect(normalizeGoogleAddressComponents([])).toBeNull();
  });

  it('maps Google location_type honestly to Building, Street, and Approximate Location tiers', () => {
    expect(getGoogleMatchPrecision({ locationType: 'ROOFTOP' })).toEqual({
      precision: 'building',
      label: 'Building',
      zoom: GOOGLE_STREET_ZOOM,
      isApproximate: false,
    });

    expect(getGoogleMatchPrecision({ locationType: 'RANGE_INTERPOLATED' })).toEqual({
      precision: 'street',
      label: 'Street',
      zoom: GOOGLE_STREET_ZOOM,
      isApproximate: false,
    });

    expect(
      getGoogleMatchPrecision({
        locationType: 'GEOMETRIC_CENTER',
        types: ['sublocality'],
        address: { suburb: 'Sector 23' },
      })
    ).toEqual({
      precision: 'area',
      label: 'Approximate Location',
      zoom: GOOGLE_LOCALITY_ZOOM,
      isApproximate: true,
    });

    expect(
      getGoogleMatchPrecision({
        locationType: 'APPROXIMATE',
        types: ['locality', 'political'],
        address: { city: 'Ghaziabad' },
      })
    ).toEqual({
      precision: 'area',
      label: 'Approximate Location',
      zoom: GOOGLE_BROAD_AREA_ZOOM,
      isApproximate: true,
    });
  });

  it('normalizes valid Geocoder and Places results and rejects invalid coordinates', () => {
    const geo = normalizeGoogleGeocoderResult({
      place_id: 'gp-1',
      formatted_address: '291, Sanjay Nagar, Ghaziabad, Uttar Pradesh 201002, India',
      types: ['street_address'],
      geometry: {
        location: { lat: () => 28.6951234, lng: () => 77.4545678 },
        location_type: 'ROOFTOP',
      },
      address_components: [{ long_name: '291', types: ['street_number'] }],
    });
    expect(geo).toMatchObject({
      id: 'gp-1',
      latitude: 28.695123,
      longitude: 77.454568,
      precision: 'building',
      precisionLabel: 'Building',
      zoom: GOOGLE_STREET_ZOOM,
      isApproximate: false,
      provider: 'google',
    });

    const place = normalizeGooglePlaceResult({
      id: 'pn-1',
      formattedAddress: 'Sector 23, Sanjay Nagar, Ghaziabad, Uttar Pradesh, India',
      location: { lat: () => 28.692, lng: () => 77.455 },
      types: ['sublocality'],
      addressComponents: [{ longText: 'Sector 23', types: ['sublocality'] }],
    });
    expect(place).toMatchObject({
      id: 'pn-1',
      latitude: 28.692,
      longitude: 77.455,
      precision: 'area',
      precisionLabel: 'Approximate Location',
      zoom: GOOGLE_LOCALITY_ZOOM,
      isApproximate: true,
      provider: 'google',
    });

    expect(
      normalizeGooglePlaceResult({
        id: 'bad',
        formattedAddress: 'Nowhere',
        location: { lat: () => 999, lng: () => 0 },
      })
    ).toBeNull();
  });
});
