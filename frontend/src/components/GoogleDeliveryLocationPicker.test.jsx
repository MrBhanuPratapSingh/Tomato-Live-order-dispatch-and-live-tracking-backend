import { useState } from 'react';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import GoogleDeliveryLocationPicker from './GoogleDeliveryLocationPicker.jsx';
import { EMPTY_DELIVERY_LOCATION } from './LeafletDeliveryLocationPicker.jsx';

const mockFetchAutocompleteSuggestions = vi.fn();
const mockFetchFields = vi.fn();
const mockGeocode = vi.fn();
const mockCircleSetOptions = vi.fn();
const mockCircleSetMap = vi.fn();
const mockDotSetOptions = vi.fn();
const mockDotSetMap = vi.fn();
const mapSpy = {
  setCenter: vi.fn(),
  setZoom: vi.fn(),
  panTo: vi.fn(),
  onClick: null,
  onDragEnd: null,
  onApiError: null,
};

vi.mock('@vis.gl/react-google-maps', () => ({
  APIProvider: ({ children, onError }) => {
    mapSpy.onApiError = onError || null;
    return <div data-testid="mock-google-api-provider">{children}</div>;
  },
  Map: ({ children, mapTypeId, maxZoom, onClick }) => {
    mapSpy.onClick = onClick || null;
    return (
      <div
        data-testid="mock-google-map"
        data-map-type={mapTypeId}
        data-max-zoom={maxZoom}
      >
        {children}
        <button
          type="button"
          data-testid="simulate-google-map-click"
          onClick={() => onClick?.({ detail: { latLng: { lat: 28.6935, lng: 77.456 } } })}
        >
          Click Google Map
        </button>
      </div>
    );
  },
  Marker: ({ position, draggable, onDragEnd }) => {
    mapSpy.onDragEnd = onDragEnd || null;
    return (
      <div
        data-testid="mock-google-marker"
        data-position={`${position?.lat},${position?.lng}`}
        data-draggable={String(Boolean(draggable))}
      >
        <button
          type="button"
          data-testid="simulate-google-marker-drag"
          onClick={() =>
            onDragEnd?.({
              latLng: { lat: () => 28.6942, lng: () => 77.4571 },
            })
          }
        >
          Drag Google Marker
        </button>
      </div>
    );
  },
  AdvancedMarker: ({ position, draggable, onDragEnd }) => (
    <div
      data-testid="mock-google-advanced-marker"
      data-position={`${position?.lat},${position?.lng}`}
      data-draggable={String(Boolean(draggable))}
    >
      <button
        type="button"
        data-testid="simulate-google-marker-drag"
        onClick={() =>
          onDragEnd?.({
            latLng: { lat: () => 28.6942, lng: () => 77.4571 },
          })
        }
      >
        Drag Google Marker
      </button>
    </div>
  ),
  useMap: () => ({
    setCenter: mapSpy.setCenter,
    setZoom: mapSpy.setZoom,
    panTo: mapSpy.panTo,
  }),
  useMapsLibrary: (name) => {
    if (name === 'places') {
      return {
        AutocompleteSessionToken: class MockSessionToken {},
        AutocompleteSuggestion: {
          fetchAutocompleteSuggestions: (...args) => mockFetchAutocompleteSuggestions(...args),
        },
      };
    }
    if (name === 'geocoding') {
      return {
        Geocoder: class MockGeocoder {
          geocode(...args) {
            return mockGeocode(...args);
          }
        },
      };
    }
    return null;
  },
}));

function StatefulGooglePicker({ onFallback }) {
  const [value, setValue] = useState(EMPTY_DELIVERY_LOCATION);
  return <GoogleDeliveryLocationPicker value={value} onChange={setValue} onFallback={onFallback} />;
}

describe('GoogleDeliveryLocationPicker', () => {
  const originalGeolocation = navigator.geolocation;
  const originalGoogle = window.google;

  beforeEach(() => {
    vi.clearAllMocks();
    vi.stubEnv('VITE_GOOGLE_MAPS_API_KEY', 'test-placeholder-key');
    vi.stubEnv('VITE_GOOGLE_MAPS_MAP_ID', '');
    mockFetchAutocompleteSuggestions.mockReset();
    mockFetchFields.mockReset();
    mockGeocode.mockReset();
    mapSpy.setCenter.mockClear();
    mapSpy.setZoom.mockClear();
    mapSpy.panTo.mockClear();

    window.google = {
      maps: {
        SymbolPath: { CIRCLE: 0 },
        Circle: class MockCircle {
          constructor(opts) {
            mockCircleSetOptions(opts);
          }
          setOptions(opts) {
            mockCircleSetOptions(opts);
          }
          setMap(map) {
            mockCircleSetMap(map);
          }
        },
        Marker: class MockDotMarker {
          constructor(opts) {
            mockDotSetOptions(opts);
          }
          setOptions(opts) {
            mockDotSetOptions(opts);
          }
          setMap(map) {
            mockDotSetMap(map);
          }
        },
      },
    };
  });

  afterEach(() => {
    vi.unstubAllEnvs();
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: originalGeolocation,
    });
    window.google = originalGoogle;
  });

  it('uses Places API (New) AutocompleteSuggestion, preserves full typed address, toggles Street/Satellite, and requires entrance confirmation', async () => {
    const typedAddress =
      'House 291, G Block, Sector 23, Sanjay Nagar, Ghaziabad, Uttar Pradesh, India';
    const fakePlace = {
      id: 'place-sec23',
      formattedAddress: 'Sector 23, Sanjay Nagar, Ghaziabad, Uttar Pradesh, India',
      location: { lat: () => 28.6931, lng: () => 77.4552 },
      types: ['sublocality'],
      addressComponents: [
        { longText: 'Sector 23', types: ['sublocality_level_1', 'sublocality'] },
        { longText: 'Ghaziabad', types: ['locality'] },
        { longText: 'Uttar Pradesh', types: ['administrative_area_level_1'] },
        { longText: 'India', types: ['country'] },
      ],
      fetchFields: mockFetchFields.mockResolvedValue(undefined),
    };
    mockFetchAutocompleteSuggestions.mockResolvedValueOnce({
      suggestions: [
        {
          placePrediction: {
            placeId: 'place-sec23',
            text: { text: 'Sector 23, Sanjay Nagar, Ghaziabad, Uttar Pradesh, India' },
            toPlace: () => fakePlace,
          },
        },
      ],
    });

    render(<StatefulGooglePicker />);

    expect(screen.getByTestId('mock-google-map')).toHaveAttribute('data-max-zoom', '19');
    expect(screen.getByTestId('mock-google-map')).toHaveAttribute('data-map-type', 'roadmap');

    fireEvent.change(screen.getByLabelText('Search Delivery Address'), {
      target: { value: typedAddress },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));

    const option = await screen.findByRole('option', { name: /Sector 23, Sanjay Nagar/i });
    expect(mockFetchAutocompleteSuggestions).toHaveBeenCalledWith(
      expect.objectContaining({ input: typedAddress, includedRegionCodes: ['in'] })
    );

    fireEvent.click(option);

    await waitFor(() => {
      expect(screen.getByLabelText('Delivery Address')).toHaveValue(typedAddress);
    });
    expect(mockFetchFields).toHaveBeenCalledWith({
      fields: ['location', 'formattedAddress', 'addressComponents', 'displayName', 'types'],
    });
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.693100, 77.455200');
    expect(screen.getAllByText('Approximate Location').length).toBeGreaterThanOrEqual(1);
    expect(mapSpy.setCenter).toHaveBeenLastCalledWith({ lat: 28.6931, lng: 77.4552 });
    expect(mapSpy.setZoom).toHaveBeenLastCalledWith(17);

    // Switch to Satellite (hybrid with labels).
    fireEvent.click(screen.getByRole('button', { name: 'Satellite' }));
    expect(screen.getByTestId('mock-google-map')).toHaveAttribute('data-map-type', 'hybrid');

    // Confirm requires explicit entrance checkbox.
    expect(screen.getByRole('button', { name: 'Confirm Delivery Location' })).toBeDisabled();
    fireEvent.click(screen.getByRole('checkbox', { name: /I confirm this map pin/i }));
    fireEvent.click(screen.getByRole('button', { name: 'Confirm Delivery Location' }));

    expect(await screen.findByText('Delivery location confirmed')).toBeInTheDocument();
    expect(screen.getByText('Manually verified pin (approximate source)')).toBeInTheDocument();
    expect(screen.getByText('Confirmed Pin: 28.693100, 77.455200')).toBeInTheDocument();
  });

  it('tracks GPS accuracy circle, preserves manual address on drag, and triggers fallback on auth/load error', async () => {
    const manualAddress =
      'House 291, G Block, Sector 23, Sanjay Nagar, Ghaziabad, Uttar Pradesh, India';
    const getCurrentPosition = vi.fn((success) => {
      success({ coords: { latitude: 28.6926, longitude: 77.4542, accuracy: 180 } });
    });
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: { getCurrentPosition },
    });
    mockGeocode
      .mockResolvedValueOnce({
        results: [
          {
            place_id: 'g1',
            formatted_address: 'Ghaziabad, Uttar Pradesh, 201001, India',
            types: ['locality'],
            geometry: {
              location: { lat: () => 28.6926, lng: () => 77.4542 },
              location_type: 'APPROXIMATE',
            },
            address_components: [{ long_name: 'Ghaziabad', types: ['locality'] }],
          },
        ],
      })
      .mockResolvedValueOnce({
        results: [
          {
            place_id: 'g2',
            formatted_address: 'Sanjay Nagar Main Road, Ghaziabad, Uttar Pradesh, India',
            types: ['route'],
            geometry: {
              location: { lat: () => 28.6942, lng: () => 77.4571 },
              location_type: 'RANGE_INTERPOLATED',
            },
            address_components: [{ long_name: 'Sanjay Nagar Main Road', types: ['route'] }],
          },
        ],
      });

    const onFallback = vi.fn();
    render(<StatefulGooglePicker onFallback={onFallback} />);

    fireEvent.click(screen.getByRole('button', { name: /Use My Current Location/i }));

    expect(await screen.findByTestId('gps-status')).toHaveTextContent('GPS detected ±180 metres');
    expect(mockCircleSetOptions).toHaveBeenCalledWith(
      expect.objectContaining({
        center: { lat: 28.6926, lng: 77.4542 },
        radius: 180,
      })
    );
    expect(screen.getByText(/insufficient for house-level placement/i)).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText('Delivery Address'), {
      target: { value: manualAddress },
    });

    // Drag pin to building entrance -> raw GPS dot renders and manual address stays intact.
    fireEvent.click(screen.getByTestId('simulate-google-marker-drag'));

    await waitFor(() => {
      expect(mockDotSetOptions).toHaveBeenCalledWith(
        expect.objectContaining({ position: { lat: 28.6926, lng: 77.4542 } })
      );
    });
    expect(screen.getByLabelText('Delivery Address')).toHaveValue(manualAddress);
    const panel = screen.getByTestId('location-separation-panel');
    expect(panel).toHaveTextContent('28.692600, 77.454200');
    expect(panel).toHaveTextContent('28.694200, 77.457100');
    expect(panel).toHaveTextContent('Manually moved from GPS · unconfirmed');

    // Triggering auth failure calls onFallback without exposing any key.
    act(() => {
      window.gm_authFailure?.();
    });
    expect(onFallback).toHaveBeenCalledWith(
      expect.stringContaining('Switched to OpenStreetMap fallback')
    );

    act(() => {
      mapSpy.onApiError?.(new Error('load failed'));
    });
    expect(onFallback).toHaveBeenCalledTimes(2);
  });
});
