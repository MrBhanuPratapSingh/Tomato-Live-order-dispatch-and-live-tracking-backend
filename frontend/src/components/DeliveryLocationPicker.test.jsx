import { useState } from 'react';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import DeliveryLocationPicker, { EMPTY_DELIVERY_LOCATION } from './DeliveryLocationPicker.jsx';

vi.mock('./GoogleDeliveryLocationPicker.jsx', () => ({
  default: ({ onFallback }) => (
    <div data-testid="mock-google-picker">
      <button
        type="button"
        onClick={() => onFallback?.('Google Maps could not load. Switched to OpenStreetMap fallback.')}
      >
        Trigger Google Fallback
      </button>
    </div>
  ),
}));

const mockSearchAddresses = vi.fn();
const mockReverseGeocode = vi.fn();

vi.mock('../utils/geocoding.js', async () => {
  const actual = await vi.importActual('../utils/geocoding.js');
  return {
    ...actual,
    searchAddresses: (...args) => mockSearchAddresses(...args),
    reverseGeocode: (...args) => mockReverseGeocode(...args),
  };
});

// Capture Leaflet map interactions so tests can realistically exercise click, dragend, zoom, and pan flows.
const mapCallbacks = {
  onClick: null,
  onDragEnd: null,
  onZoomEnd: null,
  setView: vi.fn(),
  panTo: vi.fn(),
  getZoom: vi.fn(() => 5),
};

vi.mock('react-leaflet', () => ({
  MapContainer: ({ children, center, zoom, maxZoom }) => (
    <div
      data-testid="mock-leaflet-map"
      data-center={center?.join(',')}
      data-zoom={zoom}
      data-max-zoom={maxZoom}
    >
      {children}
      <button
        type="button"
        data-testid="simulate-map-click"
        onClick={() => mapCallbacks.onClick?.({ latlng: { lat: 19.076, lng: 72.8777 } })}
      >
        Simulate Map Click
      </button>
    </div>
  ),
  TileLayer: ({ url, maxZoom, maxNativeZoom, zIndex, eventHandlers }) => (
    <div
      data-testid="mock-tile-layer"
      data-url={url}
      data-max-zoom={maxZoom}
      data-max-native-zoom={maxNativeZoom}
      data-z-index={zIndex}
    >
      {eventHandlers?.tileerror ? (
        <button
          type="button"
          data-testid="simulate-tile-error"
          onClick={() => eventHandlers.tileerror()}
        >
          Simulate Tile Error
        </button>
      ) : null}
    </div>
  ),
  Circle: ({ center, radius }) => (
    <div
      data-testid="mock-gps-circle"
      data-center={center?.join(',')}
      data-radius={radius}
    />
  ),
  CircleMarker: ({ center }) => (
    <div data-testid="mock-gps-dot" data-center={center?.join(',')} />
  ),
  Popup: ({ children }) => <div>{children}</div>,
  Marker: ({ position, draggable, autoPan, icon, eventHandlers, children }) => {
    mapCallbacks.onDragEnd = eventHandlers?.dragend || null;
    return (
      <div
        data-testid="mock-marker"
        data-position={position?.join(',')}
        data-draggable={String(Boolean(draggable))}
        data-auto-pan={String(Boolean(autoPan))}
        data-icon-anchor={icon?.options?.iconAnchor?.join(',')}
      >
        {children}
        <button
          type="button"
          data-testid="simulate-marker-drag"
          onClick={() =>
            eventHandlers?.dragend?.({
              target: {
                getLatLng: () => ({ lat: 19.0825, lng: 72.8811 }),
              },
            })
          }
        >
          Simulate Marker Drag
        </button>
      </div>
    );
  },
  useMap: () => ({
    setView: mapCallbacks.setView,
    panTo: mapCallbacks.panTo,
    getZoom: mapCallbacks.getZoom,
  }),
  useMapEvents: (handlers) => {
    mapCallbacks.onClick = handlers?.click || null;
    mapCallbacks.onZoomEnd = handlers?.zoomend || null;
    return null;
  },
}));

function StatefulPicker({ initialValue = EMPTY_DELIVERY_LOCATION, onChangeSpy, resetKey = null }) {
  const [value, setValue] = useState(initialValue);
  return (
    <DeliveryLocationPicker
      value={value}
      resetKey={resetKey}
      onChange={(next) => {
        setValue(next);
        onChangeSpy?.(next);
      }}
    />
  );
}

describe('DeliveryLocationPicker', () => {
  const originalGeolocation = navigator.geolocation;

  beforeEach(() => {
    vi.clearAllMocks();
    mapCallbacks.onClick = null;
    mapCallbacks.onDragEnd = null;
    mapCallbacks.onZoomEnd = null;
    mapCallbacks.setView.mockClear();
    mapCallbacks.panTo.mockClear();
    mockSearchAddresses.mockReset();
    mockReverseGeocode.mockReset();
    mockSearchAddresses.mockResolvedValue([]);
    mockReverseGeocode.mockResolvedValue(null);
  });

  afterEach(() => {
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: originalGeolocation,
    });
  });

  it('does not request geolocation until the customer clicks Use My Current Location', async () => {
    const getCurrentPosition = vi.fn((success) => {
      success({ coords: { latitude: 28.6139, longitude: 77.209 } });
    });
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: { getCurrentPosition },
    });
    mockReverseGeocode.mockResolvedValueOnce({
      displayName: 'India Gate, New Delhi',
      latitude: 28.6139,
      longitude: 77.209,
    });

    render(<StatefulPicker />);

    expect(getCurrentPosition).not.toHaveBeenCalled();
    expect(screen.queryByTestId('mock-marker')).not.toBeInTheDocument();
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('Not selected yet');

    fireEvent.click(screen.getByRole('button', { name: /Use My Current Location/i }));

    expect(getCurrentPosition).toHaveBeenCalledTimes(1);
    expect(await screen.findByDisplayValue('India Gate, New Delhi')).toBeInTheDocument();
    expect(screen.getByTestId('mock-marker')).toHaveAttribute('data-position', '28.6139,77.209');
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.613900, 77.209000');
    // Confirm remains disabled until the customer explicitly verifies the entrance pin.
    expect(screen.getByRole('button', { name: 'Confirm Delivery Location' })).toBeDisabled();
    fireEvent.click(screen.getByRole('checkbox', { name: /I confirm this map pin/i }));
    expect(screen.getByRole('button', { name: 'Confirm Delivery Location' })).toBeEnabled();
  });

  it.each([
    [1, /permission denied/i],
    [2, /unavailable/i],
    [3, /timed out/i],
  ])('handles geolocation error code %i gracefully', async (code, expectedPattern) => {
    const getCurrentPosition = vi.fn((_success, error) => {
      error({ code });
    });
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: { getCurrentPosition },
    });

    render(<StatefulPicker />);
    fireEvent.click(screen.getByRole('button', { name: /Use My Current Location/i }));

    expect(await screen.findByRole('alert')).toHaveTextContent(expectedPattern);
    expect(screen.getByTestId('gps-status')).toHaveTextContent(
      code === 1 ? 'GPS permission denied' : 'GPS unavailable'
    );
    expect(screen.getByRole('button', { name: 'Retry Location' })).toBeInTheDocument();
    expect(screen.queryByTestId('mock-marker')).not.toBeInTheDocument();
  });

  it('handles browsers without geolocation support gracefully', async () => {
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: undefined,
    });

    render(<StatefulPicker />);
    fireEvent.click(screen.getByRole('button', { name: /Use My Current Location/i }));

    expect(await screen.findByRole('alert')).toHaveTextContent(/not supported/i);
  });

  it('searches addresses, displays suggestions, and updates marker and coordinates on selection', async () => {
    mockSearchAddresses.mockResolvedValueOnce([
      {
        id: 'p1',
        displayName: 'Connaught Place, New Delhi, 110001',
        latitude: 28.6315,
        longitude: 77.2167,
      },
      {
        id: 'p2',
        displayName: 'Karol Bagh, New Delhi, 110005',
        latitude: 28.6519,
        longitude: 77.1909,
      },
    ]);

    render(<StatefulPicker />);

    const searchInput = screen.getByLabelText('Search Delivery Address');
    fireEvent.change(searchInput, { target: { value: 'Connaught' } });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));

    expect(await screen.findByRole('listbox', { name: 'Address suggestions' })).toBeInTheDocument();
    expect(mockSearchAddresses).toHaveBeenCalledWith('Connaught', expect.any(Object));

    fireEvent.click(screen.getByRole('option', { name: /Connaught Place, New Delhi, 110001/i }));

    expect(screen.getByLabelText('Delivery Address')).toHaveValue(
      'Connaught Place, New Delhi, 110001'
    );
    expect(screen.getByTestId('mock-marker')).toHaveAttribute('data-position', '28.6315,77.2167');
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.631500, 77.216700');
    expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
  });

  it('triggers address search on Enter key without submitting the parent form', async () => {
    const parentSubmit = vi.fn((e) => e.preventDefault());
    mockSearchAddresses.mockResolvedValueOnce([]);

    render(
      <form onSubmit={parentSubmit}>
        <StatefulPicker />
      </form>
    );

    const searchInput = screen.getByLabelText('Search Delivery Address');
    fireEvent.change(searchInput, { target: { value: 'Unknown Place 99999' } });
    fireEvent.keyDown(searchInput, { key: 'Enter' });

    expect(await screen.findByText(/No matching locations found/i)).toBeInTheDocument();
    expect(parentSubmit).not.toHaveBeenCalled();
  });

  it('updates coordinates on map click and marker drag, and supports confirm and change location', async () => {
    mockReverseGeocode
      .mockResolvedValueOnce({
        displayName: 'Bandra Kurla Complex, Mumbai',
        latitude: 19.076,
        longitude: 72.8777,
      })
      .mockResolvedValueOnce({
        displayName: 'Santacruz East, Mumbai',
        latitude: 19.0825,
        longitude: 72.8811,
      });

    render(<StatefulPicker />);

    expect(screen.getByRole('button', { name: 'Confirm Delivery Location' })).toBeDisabled();

    // Click map to place pin
    fireEvent.click(screen.getByTestId('simulate-map-click'));

    expect(await screen.findByDisplayValue('Bandra Kurla Complex, Mumbai')).toBeInTheDocument();
    expect(screen.getByTestId('mock-marker')).toHaveAttribute('data-position', '19.076,72.8777');
    expect(screen.getByTestId('mock-marker')).toHaveAttribute('data-draggable', 'true');

    // Drag marker to refine location
    fireEvent.click(screen.getByTestId('simulate-marker-drag'));

    await waitFor(() => {
      expect(screen.getByDisplayValue('Santacruz East, Mumbai')).toBeInTheDocument();
    });
    expect(screen.getByTestId('mock-marker')).toHaveAttribute('data-position', '19.0825,72.8811');
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('19.082500, 72.881100');

    // Confirm location requires explicit entrance verification checkbox and locks inputs/dragging
    expect(screen.getByRole('button', { name: 'Confirm Delivery Location' })).toBeDisabled();
    fireEvent.click(screen.getByRole('checkbox', { name: /I confirm this map pin/i }));
    fireEvent.click(screen.getByRole('button', { name: 'Confirm Delivery Location' }));

    expect(await screen.findByText('Delivery location confirmed')).toBeInTheDocument();
    expect(screen.getByTestId('mock-marker')).toHaveAttribute('data-draggable', 'false');
    expect(screen.getByLabelText('Delivery Address')).toBeDisabled();

    // Change location unlocks editing/dragging and clears entrance verification checkbox
    fireEvent.click(screen.getByRole('button', { name: 'Change Location' }));

    expect(screen.getByRole('checkbox', { name: /I confirm this map pin/i })).not.toBeChecked();
    expect(screen.getByRole('button', { name: 'Confirm Delivery Location' })).toBeDisabled();
    expect(screen.getByTestId('mock-marker')).toHaveAttribute('data-draggable', 'true');
    expect(screen.getByLabelText('Delivery Address')).toBeEnabled();
  });

  it('preserves full searched address when selecting a less-specific suggestion and keeps exact coordinates separate', async () => {
    const fullQuery = 'Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India, Block G 219';
    mockSearchAddresses.mockResolvedValueOnce([
      {
        id: 'gzb-1',
        displayName: 'Ghaziabad, Uttar Pradesh, 201001, India',
        latitude: 28.6692,
        longitude: 77.4538,
      },
    ]);

    render(<StatefulPicker />);

    fireEvent.change(screen.getByLabelText('Search Delivery Address'), {
      target: { value: fullQuery },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    fireEvent.click(
      await screen.findByRole('option', { name: /Ghaziabad, Uttar Pradesh, 201001, India/i })
    );

    expect(screen.getByLabelText('Search Delivery Address')).toHaveValue(fullQuery);
    expect(screen.getByLabelText('Delivery Address')).toHaveValue(fullQuery);
    expect(screen.getByTestId('mock-marker')).toHaveAttribute('data-position', '28.6692,77.4538');
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.669200, 77.453800');
    expect(screen.getByText(/Kept your full searched address/i)).toBeInTheDocument();
  });

  it('does not silently retain an old searched address when moving the map pin or getting a new GPS fix', async () => {
    const fullQuery = 'Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India, Block G 219';
    mockSearchAddresses.mockResolvedValueOnce([
      {
        id: 'gzb-1',
        displayName: 'Ghaziabad, Uttar Pradesh, 201001, India',
        latitude: 28.6692,
        longitude: 77.4538,
      },
    ]);
    mockReverseGeocode
      .mockResolvedValueOnce({
        displayName: 'Bandra Kurla Complex, Mumbai, India',
        latitude: 19.076,
        longitude: 72.8777,
      })
      .mockResolvedValueOnce({
        displayName: 'Connaught Place, New Delhi, India',
        latitude: 28.6315,
        longitude: 77.2167,
      });

    const getCurrentPosition = vi.fn((success) => {
      success({ coords: { latitude: 28.6315, longitude: 77.2167 } });
    });
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: { getCurrentPosition },
    });

    render(<StatefulPicker />);

    // Select a search location where the full searched address was preserved
    fireEvent.change(screen.getByLabelText('Search Delivery Address'), {
      target: { value: fullQuery },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    fireEvent.click(
      await screen.findByRole('option', { name: /Ghaziabad, Uttar Pradesh, 201001, India/i })
    );
    expect(screen.getByLabelText('Delivery Address')).toHaveValue(fullQuery);

    // Moving the map pin must reverse-geocode the new coordinates and NOT keep the old searched address
    fireEvent.click(screen.getByTestId('simulate-map-click'));

    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('19.076000, 72.877700');
    expect(await screen.findByDisplayValue('Bandra Kurla Complex, Mumbai, India')).toBeInTheDocument();
    expect(screen.getByLabelText('Delivery Address')).not.toHaveValue(fullQuery);

    // New GPS fix also updates coordinates and reverse-geocodes fresh
    fireEvent.click(screen.getByRole('button', { name: /Use My Current Location/i }));

    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.631500, 77.216700');
    expect(await screen.findByDisplayValue('Connaught Place, New Delhi, India')).toBeInTheDocument();
  });

  it('preserves manually entered address text when pin moves and clearly asks user to verify it', async () => {
    mockReverseGeocode
      .mockResolvedValueOnce({
        displayName: 'Bandra Kurla Complex, Mumbai',
        latitude: 19.076,
        longitude: 72.8777,
      })
      .mockResolvedValueOnce({
        displayName: 'Santacruz East, Mumbai',
        latitude: 19.0825,
        longitude: 72.8811,
      });

    render(<StatefulPicker />);

    fireEvent.click(screen.getByTestId('simulate-map-click'));
    expect(await screen.findByDisplayValue('Bandra Kurla Complex, Mumbai')).toBeInTheDocument();

    const manualAddress = 'Block G 219, Flat 2, Near Park Gate';
    fireEvent.change(screen.getByLabelText('Delivery Address'), {
      target: { value: manualAddress },
    });

    // Drag marker to new coordinates
    fireEvent.click(screen.getByTestId('simulate-marker-drag'));

    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('19.082500, 72.881100');
    expect(screen.getByLabelText('Delivery Address')).toHaveValue(manualAddress);

    const warning = await screen.findByRole('status');
    expect(warning).toHaveTextContent(/manually entered address was kept/i);
    expect(warning).toHaveTextContent(/please verify it matches this location/i);
    expect(warning).toHaveTextContent(/Santacruz East, Mumbai/i);
  });

  it('configures maxZoom=19, precision-based zoom (16/17/18), teardrop anchor, autoPan, and Recenter on Pin', async () => {
    mockSearchAddresses.mockResolvedValueOnce([
      {
        id: 'bld-1',
        displayName: 'House 10, MG Road, Bengaluru',
        latitude: 12.9756,
        longitude: 77.6066,
        addresstype: 'house',
        address: { house_number: '10', road: 'MG Road' },
      },
      {
        id: 'loc-1',
        displayName: 'Sanjay Nagar, Ghaziabad, Uttar Pradesh',
        latitude: 28.6987,
        longitude: 77.4545,
        addresstype: 'suburb',
        isFallback: true,
        fallbackQuery: 'Sanjay Nagar, Ghaziabad, Uttar Pradesh',
      },
      {
        id: 'city-1',
        displayName: 'Ghaziabad, Uttar Pradesh, 201001, India',
        latitude: 28.6692,
        longitude: 77.4538,
        addresstype: 'city',
      },
    ]);

    render(<StatefulPicker />);

    expect(screen.getByTestId('mock-leaflet-map')).toHaveAttribute('data-max-zoom', '19');
    const baseTileLayer = screen.getAllByTestId('mock-tile-layer')[0];
    expect(baseTileLayer).toHaveAttribute('data-max-zoom', '19');
    expect(baseTileLayer).toHaveAttribute('data-max-native-zoom', '19');
    expect(screen.queryByRole('button', { name: /Recenter on Pin/i })).not.toBeInTheDocument();

    // Only one Delivery Address field exists.
    expect(screen.getAllByLabelText(/Delivery Address/i)).toHaveLength(2); // Search Delivery Address + Delivery Address

    fireEvent.change(screen.getByLabelText('Search Delivery Address'), {
      target: { value: 'Sanjay Nagar, Ghaziabad, Block G 219' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));

    // Fallback notice and match precision badges render honestly.
    expect(
      await screen.findByText(/No exact house\/block match found\. Showing nearest verified results/i)
    ).toBeInTheDocument();
    expect(screen.getByText('Building')).toBeInTheDocument();
    expect(screen.getAllByText('Approximate Location')).toHaveLength(1);
    expect(screen.getAllByText('Approximate Area')).toHaveLength(1);

    // Selecting a Building zooms to 18 immediately (animate: false for large jump from zoom 5).
    fireEvent.click(screen.getByRole('option', { name: /House 10, MG Road, Bengaluru/i }));
    expect(mapCallbacks.setView).toHaveBeenLastCalledWith([12.9756, 77.6066], 18, {
      animate: false,
    });

    // Teardrop marker is anchored at bottom tip and supports autoPan.
    const marker = screen.getByTestId('mock-marker');
    expect(marker).toHaveAttribute('data-icon-anchor', '16,41');
    expect(marker).toHaveAttribute('data-auto-pan', 'true');

    // Recenter on Pin button centers the selected marker without zooming out.
    mapCallbacks.getZoom.mockReturnValueOnce(18);
    fireEvent.click(screen.getByRole('button', { name: /Recenter on Pin/i }));
    expect(mapCallbacks.setView).toHaveBeenLastCalledWith([12.9756, 77.6066], 18, {
      animate: true,
    });

    // Map drag pans gently without overriding the user's zoom level.
    mapCallbacks.panTo.mockClear();
    fireEvent.click(screen.getByTestId('simulate-marker-drag'));
    expect(mapCallbacks.panTo).toHaveBeenCalledWith([19.0825, 72.8811], { animate: true });
  });

  it('zooms to 17 for locality matches and 16 for broader city matches with approximate area notice', async () => {
    mockSearchAddresses
      .mockResolvedValueOnce([
        {
          id: 'sub-1',
          displayName: 'Sanjay Nagar, Ghaziabad, Uttar Pradesh',
          latitude: 28.6987,
          longitude: 77.4545,
          addresstype: 'suburb',
        },
      ])
      .mockResolvedValueOnce([
        {
          id: 'cty-1',
          displayName: 'Ghaziabad, Uttar Pradesh, 201001, India',
          latitude: 28.6692,
          longitude: 77.4538,
          addresstype: 'city',
        },
      ]);

    render(<StatefulPicker />);

    fireEvent.change(screen.getByLabelText('Search Delivery Address'), {
      target: { value: 'Sanjay Nagar' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    fireEvent.click(await screen.findByRole('option', { name: /Sanjay Nagar, Ghaziabad/i }));

    expect(mapCallbacks.setView).toHaveBeenLastCalledWith([28.6987, 77.4545], 17, {
      animate: false,
    });
    expect(
      screen.getByText(/Approximate Location — zoom in or switch to Satellite view/i)
    ).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText('Search Delivery Address'), {
      target: { value: 'Ghaziabad' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    fireEvent.click(await screen.findByRole('option', { name: /Ghaziabad, Uttar Pradesh, 201001/i }));

    expect(mapCallbacks.setView).toHaveBeenLastCalledWith([28.6692, 77.4538], 16, {
      animate: false,
    });
  });

  it('switches between Street (OSM) and Satellite (Esri Imagery) layers with toggleable road/area labels and handles tile errors', () => {
    render(<StatefulPicker />);

    const initialLayers = screen.getAllByTestId('mock-tile-layer');
    expect(initialLayers[0]).toHaveAttribute(
      'data-url',
      'https://tile.openstreetmap.org/{z}/{x}/{y}.png'
    );
    expect(initialLayers[1]).toHaveAttribute(
      'data-url',
      expect.stringContaining('World_Transportation')
    );
    expect(initialLayers[1]).toHaveAttribute('data-max-native-zoom', '17');
    expect(initialLayers[1]).toHaveAttribute('data-max-zoom', '19');
    expect(initialLayers[2]).toHaveAttribute(
      'data-url',
      expect.stringContaining('World_Boundaries_and_Places')
    );
    expect(initialLayers[2]).toHaveAttribute('data-max-native-zoom', '17');
    expect(initialLayers[2]).toHaveAttribute('data-max-zoom', '19');
    expect(screen.getByRole('button', { name: 'Street' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('button', { name: /Road & Area Labels/i })).toHaveAttribute(
      'aria-pressed',
      'true'
    );

    fireEvent.click(screen.getByTestId('simulate-tile-error'));
    expect(screen.getByText(/Some map tiles could not be loaded/i)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Satellite' }));
    expect(screen.getByRole('button', { name: 'Satellite' })).toHaveAttribute(
      'aria-pressed',
      'true'
    );
    const satLayers = screen.getAllByTestId('mock-tile-layer');
    expect(satLayers).toHaveLength(3);
    expect(satLayers[0]).toHaveAttribute('data-url', expect.stringContaining('World_Imagery'));
    expect(satLayers[0]).toHaveAttribute('data-max-zoom', '19');
    expect(satLayers[0]).toHaveAttribute('data-z-index', '1');
    expect(satLayers[1]).toHaveAttribute('data-url', expect.stringContaining('World_Transportation'));
    expect(satLayers[1]).toHaveAttribute('data-z-index', '10');
    expect(satLayers[2]).toHaveAttribute(
      'data-url',
      expect.stringContaining('World_Boundaries_and_Places')
    );
    expect(satLayers[2]).toHaveAttribute('data-z-index', '20');
    expect(screen.queryByText(/Some map tiles could not be loaded/i)).not.toBeInTheDocument();

    // Toggling labels off leaves only the base layer.
    fireEvent.click(screen.getByRole('button', { name: /Road & Area Labels/i }));
    expect(screen.getByRole('button', { name: /Road & Area Labels/i })).toHaveAttribute(
      'aria-pressed',
      'false'
    );
    expect(screen.getAllByTestId('mock-tile-layer')).toHaveLength(1);
  });

  it('requests fresh GPS position (maximumAge: 0), zooms to 17/16, shows hierarchy and Retry Location', async () => {
    let pendingSuccess;
    const getCurrentPosition = vi
      .fn()
      .mockImplementationOnce((success) => {
        pendingSuccess = success;
      })
      .mockImplementationOnce((success) => {
        success({ coords: { latitude: 28.6318, longitude: 77.4712, accuracy: 450 } });
      });
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: { getCurrentPosition },
    });
    mockReverseGeocode
      .mockResolvedValueOnce({
        displayName: 'Ghaziabad, Uttar Pradesh, 201001, India',
        latitude: 28.6314,
        longitude: 77.4709,
        name: '',
        category: 'highway',
        type: 'residential',
        addresstype: 'residential',
        address: {
          city: 'Ghaziabad',
          state_district: 'Ghaziabad',
          state: 'Uttar Pradesh',
          postcode: '201001',
          country: 'India',
        },
      })
      .mockRejectedValueOnce(
        new Error('Network error while reaching the address service. Please check your connection and try again.')
      );

    render(<StatefulPicker />);

    fireEvent.click(screen.getByRole('button', { name: /Use My Current Location/i }));
    expect(screen.getByRole('button', { name: /Detecting location/i })).toBeDisabled();
    expect(screen.getByTestId('gps-status')).toHaveTextContent('Detecting GPS...');

    act(() => {
      pendingSuccess({ coords: { latitude: 28.6314, longitude: 77.4709, accuracy: 12.4 } });
    });

    expect(getCurrentPosition).toHaveBeenCalledWith(
      expect.any(Function),
      expect.any(Function),
      expect.objectContaining({ enableHighAccuracy: true, maximumAge: 0 })
    );
    expect(mapCallbacks.setView).toHaveBeenLastCalledWith([28.6314, 77.4709], 17, {
      animate: false,
    });
    expect(screen.getByTestId('gps-status')).toHaveTextContent('GPS detected ±12 metres');
    expect(await screen.findByText('GPS ±12 m')).toBeInTheDocument();
    expect(screen.getByTestId('mock-gps-circle')).toHaveAttribute('data-radius', '12');
    expect(screen.getAllByText('Approximate Location').length).toBeGreaterThanOrEqual(1);
    expect(screen.getByLabelText('Resolved address details')).toHaveTextContent('City:Ghaziabad');
    expect(screen.getByLabelText('Resolved address details')).toHaveTextContent('State:Uttar Pradesh');
    expect(screen.getByLabelText('Resolved address details')).toHaveTextContent('Postcode:201001');
    expect(screen.queryByText(/insufficient for house-level placement/i)).not.toBeInTheDocument();
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.631400, 77.470900');

    // Second fix with poor accuracy zooms to 16, shows Retry Location, and surfaces reverse-geocode error.
    fireEvent.click(screen.getByRole('button', { name: /Use My Current Location/i }));
    expect(mapCallbacks.setView).toHaveBeenLastCalledWith([28.6318, 77.4712], 16, {
      animate: false,
    });
    expect(await screen.findByText('GPS ±450 m · Not house-level')).toBeInTheDocument();
    expect(screen.getByTestId('mock-gps-circle')).toHaveAttribute('data-radius', '450');
    expect(screen.getByText(/insufficient for house-level placement/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Retry Location' })).toBeInTheDocument();
    expect(await screen.findByText(/Network error while reaching the address service/i)).toBeInTheDocument();
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.631800, 77.471200');
  });

  it('replaces a prior Sanjay Nagar search result with fresh GPS and aborts in-flight search', async () => {
    let searchSignal;
    let resolveLateSearch;
    mockSearchAddresses
      .mockResolvedValueOnce([
        {
          id: 'sn-old',
          displayName: 'Sanjay Nagar, Ghaziabad, Uttar Pradesh, 201001, India',
          latitude: 28.631399,
          longitude: 77.470911,
          addresstype: 'locality',
          address: {
            locality: 'Sanjay Nagar',
            city: 'Ghaziabad',
            state_district: 'Ghaziabad',
            state: 'Uttar Pradesh',
            postcode: '201001',
            country: 'India',
          },
        },
      ])
      .mockImplementationOnce((_q, config) => {
        searchSignal = config?.signal;
        return new Promise((resolve) => {
          resolveLateSearch = resolve;
        });
      });

    mockReverseGeocode.mockResolvedValueOnce({
      displayName: 'Sector 23, Ghaziabad, Uttar Pradesh, 201002, India',
      latitude: 28.692627,
      longitude: 77.454339,
      addresstype: 'suburb',
      address: {
        suburb: 'Sector 23',
        city: 'Ghaziabad',
        state_district: 'Ghaziabad',
        state: 'Uttar Pradesh',
        postcode: '201002',
        country: 'India',
      },
    });

    const getCurrentPosition = vi.fn((success) => {
      success({ coords: { latitude: 28.692627, longitude: 77.454339, accuracy: 25 } });
    });
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: { getCurrentPosition },
    });

    render(<StatefulPicker />);

    // First select old Sanjay Nagar search result
    fireEvent.change(screen.getByLabelText('Search Delivery Address'), {
      target: { value: 'Sanjay Nagar, Ghaziabad' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    fireEvent.click(
      await screen.findByRole('option', { name: /Sanjay Nagar, Ghaziabad, Uttar Pradesh/i })
    );
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.631399, 77.470911');
    expect(screen.getAllByText('Approximate Area').length).toBeGreaterThanOrEqual(1);

    // Start another search that stays in-flight
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    expect(searchSignal.aborted).toBe(false);

    // Click Use My Current Location while search is pending
    fireEvent.click(screen.getByRole('button', { name: /Use My Current Location/i }));
    expect(searchSignal.aborted).toBe(true);

    // Late search resolution must NOT overwrite GPS coordinates or suggestions
    await act(async () => {
      resolveLateSearch([
        {
          id: 'late-1',
          displayName: 'Stale Late Result',
          latitude: 10.0,
          longitude: 20.0,
        },
      ]);
    });

    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.692627, 77.454339');
    expect(screen.getByTestId('gps-status')).toHaveTextContent('GPS detected ±25 metres');
    expect(await screen.findByDisplayValue('Sector 23, Ghaziabad, Uttar Pradesh, 201002, India')).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: /Stale Late Result/i })).not.toBeInTheDocument();
    expect(screen.getByTestId('mock-marker')).toHaveAttribute('data-position', '28.692627,77.454339');
    expect(mapCallbacks.setView).toHaveBeenLastCalledWith([28.692627, 77.454339], 17, {
      animate: false,
    });
  });

  it('preserves full House 291 G Block Sector 23 address on verified fallback road result and centers near Sector 23 (not 28.6314, 77.4709)', async () => {
    const exactAddress =
      'House 291, G Block, Sector 23, Sanjay Nagar, Ghaziabad, Uttar Pradesh, India';
    mockSearchAddresses.mockResolvedValueOnce([
      {
        id: 'fallback-road',
        displayName: 'Sanjay Nagar Main Road, Ghaziabad, Uttar Pradesh, 201001, India',
        name: 'Sanjay Nagar Main Road',
        latitude: 28.6901982,
        longitude: 77.4525159,
        addresstype: 'residential',
        category: 'highway',
        isFallback: true,
        fallbackQuery: 'Sanjay Nagar Road, Ghaziabad, Uttar Pradesh, India',
        address: {
          road: 'Sanjay Nagar Main Road',
          city: 'Ghaziabad',
          state_district: 'Ghaziabad',
          state: 'Uttar Pradesh',
          postcode: '201001',
          country: 'India',
        },
      },
    ]);

    render(<StatefulPicker />);

    fireEvent.change(screen.getByLabelText('Search Delivery Address'), {
      target: { value: exactAddress },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));

    expect(
      await screen.findByText(/No exact house\/block match found\. Showing nearest verified results/i)
    ).toBeInTheDocument();

    fireEvent.click(
      screen.getByRole('option', { name: /Sanjay Nagar Main Road, Ghaziabad/i })
    );

    expect(screen.getByLabelText('Delivery Address')).toHaveValue(exactAddress);
    expect(screen.getAllByText('Approximate Location').length).toBeGreaterThanOrEqual(1);
    expect(
      screen.getByText(/exact house\/block was not found in OpenStreetMap/i)
    ).toBeInTheDocument();
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.690198, 77.452516');
    expect(screen.getByTestId('selected-coordinates')).not.toHaveTextContent('28.6314');
    expect(mapCallbacks.setView).toHaveBeenLastCalledWith([28.690198, 77.452516], 17, {
      animate: false,
    });
  });

  it('separates GPS fix, geocoded match, and confirmed entrance pin while preserving manual house address', async () => {
    const manualAddress =
      'House 291, G Block, Sector 23, Sanjay Nagar, Ghaziabad, Uttar Pradesh, India';
    const getCurrentPosition = vi.fn((success) => {
      success({ coords: { latitude: 28.692623, longitude: 77.454225, accuracy: 180 } });
    });
    Object.defineProperty(navigator, 'geolocation', {
      configurable: true,
      value: { getCurrentPosition },
    });
    mockReverseGeocode
      .mockResolvedValueOnce({
        displayName: 'Ghaziabad, Uttar Pradesh, 201001, India',
        latitude: 28.692623,
        longitude: 77.454225,
        name: '',
        category: 'highway',
        type: 'residential',
        addresstype: 'residential',
        address: {
          city: 'Ghaziabad',
          state_district: 'Ghaziabad',
          state: 'Uttar Pradesh',
          postcode: '201001',
          country: 'India',
        },
      })
      .mockResolvedValueOnce({
        displayName: 'Sanjay Nagar Main Road, Ghaziabad, Uttar Pradesh, 201001, India',
        latitude: 19.0825,
        longitude: 72.8811,
        name: 'Sanjay Nagar Main Road',
        category: 'highway',
        type: 'residential',
        addresstype: 'residential',
        address: {
          road: 'Sanjay Nagar Main Road',
          city: 'Ghaziabad',
          state_district: 'Ghaziabad',
          state: 'Uttar Pradesh',
          postcode: '201001',
          country: 'India',
        },
      });

    render(<StatefulPicker />);

    fireEvent.click(screen.getByRole('button', { name: /Use My Current Location/i }));
    expect(await screen.findByText('GPS ±180 m · Not house-level')).toBeInTheDocument();
    expect(screen.getByTestId('mock-gps-circle')).toHaveAttribute('data-radius', '180');
    expect(screen.queryByTestId('mock-gps-dot')).not.toBeInTheDocument();

    // User enters exact full house address.
    fireEvent.change(screen.getByLabelText('Delivery Address'), {
      target: { value: manualAddress },
    });
    const details = screen.getByLabelText('Resolved address details');
    expect(details).toHaveTextContent('House:House 291');
    expect(details).toHaveTextContent('Block:G Block');
    expect(details).toHaveTextContent('Sector:Sector 23');
    expect(details).toHaveTextContent('City:Ghaziabad');
    expect(details).toHaveTextContent('Postcode:201001');

    // User drags pin to building entrance: GPS reference stays unchanged, raw GPS dot appears, address kept.
    fireEvent.click(screen.getByTestId('simulate-marker-drag'));

    expect(await screen.findByTestId('mock-gps-dot')).toHaveAttribute(
      'data-center',
      '28.692623,77.454225'
    );
    expect(screen.getByLabelText('Delivery Address')).toHaveValue(manualAddress);

    const panel = screen.getByTestId('location-separation-panel');
    expect(panel).toHaveTextContent('28.692623, 77.454225');
    expect(panel).toHaveTextContent('19.082500, 72.881100');
    expect(panel).toHaveTextContent('Manually moved from GPS · unconfirmed');

    // Must explicitly check entrance confirmation before confirming.
    expect(screen.getByRole('button', { name: 'Confirm Delivery Location' })).toBeDisabled();
    fireEvent.click(screen.getByRole('checkbox', { name: /I confirm this map pin/i }));
    fireEvent.click(screen.getByRole('button', { name: 'Confirm Delivery Location' }));

    expect(await screen.findByText('Delivery location confirmed')).toBeInTheDocument();
    expect(screen.getByText('Confirmed Pin: 19.082500, 72.881100')).toBeInTheDocument();
    expect(screen.getByText(manualAddress)).toBeInTheDocument();
  });

  it('uses Google Maps picker when VITE_GOOGLE_MAPS_API_KEY is set and falls back cleanly on error', () => {
    vi.stubEnv('VITE_GOOGLE_MAPS_API_KEY', 'test-placeholder-key');
    try {
      render(<StatefulPicker />);
      expect(screen.getByTestId('mock-google-picker')).toBeInTheDocument();

      fireEvent.click(screen.getByRole('button', { name: 'Trigger Google Fallback' }));

      expect(screen.queryByTestId('mock-google-picker')).not.toBeInTheDocument();
      expect(screen.getByText(/Switched to OpenStreetMap fallback/i)).toBeInTheDocument();
      expect(screen.getByTestId('mock-leaflet-map')).toBeInTheDocument();
    } finally {
      vi.unstubAllEnvs();
    }
  });
});
