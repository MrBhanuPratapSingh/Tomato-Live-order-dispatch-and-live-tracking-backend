import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import OrderTrackingPage from './OrderTrackingPage.jsx';

const mockUseAuth = vi.fn();
const mockUseOrderTracking = vi.fn();

vi.mock('../context/AuthContext.jsx', () => ({
  useAuth: () => mockUseAuth(),
}));

vi.mock('../hooks/useOrderTracking.js', () => ({
  useOrderTracking: (...args) => mockUseOrderTracking(...args),
}));

vi.mock('../components/OrderTrackingMap.jsx', () => ({
  default: ({ riderOnline, riderLocation }) => (
    <div data-testid="mock-map">
      {riderOnline && riderLocation ? 'map-rider-live' : 'map-rider-hidden'}
    </div>
  ),
}));

function renderPage(orderId = '550e8400-e29b-41d4-a716-446655440000') {
  return render(
    <MemoryRouter initialEntries={[`/orders/${orderId}/track`]}>
      <Routes>
        <Route path="/orders/:orderId/track" element={<OrderTrackingPage />} />
      </Routes>
    </MemoryRouter>
  );
}

describe('OrderTrackingPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockUseAuth.mockReturnValue({
      accessToken: 'jwt-token',
      isAuthenticated: true,
      handleAuthExpired: vi.fn(),
      login: vi.fn(),
      authNotice: null,
      clearAuthNotice: vi.fn(),
    });
  });

  it('prompts unauthenticated users to sign in', () => {
    mockUseAuth.mockReturnValue({
      accessToken: null,
      isAuthenticated: false,
      handleAuthExpired: vi.fn(),
      login: vi.fn(),
      authNotice: null,
      clearAuthNotice: vi.fn(),
    });
    mockUseOrderTracking.mockReturnValue({
      snapshot: null,
      connectionState: 'idle',
      error: null,
      reconnect: vi.fn(),
    });

    renderPage();
    expect(screen.getByRole('heading', { name: /sign in to track your order/i })).toBeInTheDocument();
  });

  it('shows PREPARING and AWAITING_RIDER states clearly without fabricating ETA', () => {
    mockUseOrderTracking.mockReturnValue({
      snapshot: {
        orderId: 'order-1',
        status: 'READY',
        assignedRiderId: null,
        riderOnline: false,
        riderLocation: null,
        restaurantLocation: { latitude: 28.6139, longitude: 77.209 },
        deliveryLocation: { latitude: 28.6319, longitude: 77.209 },
        eta: { etaMinutes: null, distanceKm: null, etaPhase: 'AWAITING_RIDER', method: null },
        updatedAt: '2026-12-23T18:30:00Z',
      },
      connectionState: 'live',
      error: null,
      reconnect: vi.fn(),
    });

    renderPage('order-1');
    expect(screen.getByText('Finding a rider')).toBeInTheDocument();
    expect(screen.getByTestId('connection-badge')).toHaveTextContent('Live');
    expect(screen.getByTestId('mock-map')).toHaveTextContent('map-rider-hidden');
  });

  it('renders live ETA, coordinates, and online badge when rider is on the way', () => {
    mockUseOrderTracking.mockReturnValue({
      snapshot: {
        orderId: 'order-1',
        status: 'PICKED_UP',
        assignedRiderId: 'rider-1',
        riderOnline: true,
        riderLocation: { latitude: 28.62, longitude: 77.209, lastUpdatedAt: '2026-12-23T18:30:10Z' },
        restaurantLocation: { latitude: 28.6139, longitude: 77.209 },
        deliveryLocation: { latitude: 28.6319, longitude: 77.209 },
        eta: { etaMinutes: 6, distanceKm: 1.72, etaPhase: 'TO_DESTINATION', method: 'HAVERSINE_ESTIMATE' },
        updatedAt: '2026-12-23T18:30:10Z',
      },
      connectionState: 'live',
      error: null,
      reconnect: vi.fn(),
    });

    renderPage('order-1');
    expect(screen.getByText('Rider on the way to you')).toBeInTheDocument();
    expect(screen.getByText('6 min')).toBeInTheDocument();
    expect(screen.getByText('Online')).toBeInTheDocument();
    expect(screen.getByTestId('mock-map')).toHaveTextContent('map-rider-live');
  });

  it('hides stale rider coordinates and shows RIDER_OFFLINE message', () => {
    mockUseOrderTracking.mockReturnValue({
      snapshot: {
        orderId: 'order-1',
        status: 'PICKED_UP',
        assignedRiderId: 'rider-1',
        riderOnline: false,
        riderLocation: { latitude: 28.62, longitude: 77.209, lastUpdatedAt: '2026-12-23T18:20:00Z' },
        restaurantLocation: { latitude: 28.6139, longitude: 77.209 },
        deliveryLocation: { latitude: 28.6319, longitude: 77.209 },
        eta: { etaMinutes: null, distanceKm: null, etaPhase: 'RIDER_OFFLINE', method: null },
        updatedAt: '2026-12-23T18:30:10Z',
      },
      connectionState: 'live',
      error: null,
      reconnect: vi.fn(),
    });

    renderPage('order-1');
    expect(screen.getByText('Rider offline')).toBeInTheDocument();
    expect(screen.getByText('Offline')).toBeInTheDocument();
    expect(screen.getByTestId('mock-map')).toHaveTextContent('map-rider-hidden');
    expect(screen.queryByText('28.62000, 77.20900')).not.toBeInTheDocument();
  });

  it('renders error alert and retry button for failed connections', () => {
    const reconnect = vi.fn();
    mockUseOrderTracking.mockReturnValue({
      snapshot: null,
      connectionState: 'error',
      error: { status: 403, message: 'You do not have permission to track this order.' },
      reconnect,
    });

    renderPage('order-1');
    expect(screen.getByRole('alert')).toHaveTextContent('Error 403');
    expect(screen.getByRole('alert')).toHaveTextContent('You do not have permission to track this order.');
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  });

  it('renders completed and cancelled states cleanly', () => {
    mockUseOrderTracking.mockReturnValue({
      snapshot: {
        orderId: 'order-1',
        status: 'DELIVERED',
        assignedRiderId: 'rider-1',
        riderOnline: false,
        riderLocation: null,
        restaurantLocation: null,
        deliveryLocation: { latitude: 28.6319, longitude: 77.209 },
        eta: { etaMinutes: 0, distanceKm: 0, etaPhase: 'COMPLETED', method: null },
        updatedAt: '2026-12-23T18:40:00Z',
      },
      connectionState: 'completed',
      error: null,
      reconnect: vi.fn(),
    });

    const { rerender } = renderPage('order-1');
    expect(screen.getByText('Order delivered')).toBeInTheDocument();
    expect(screen.getByTestId('connection-badge')).toHaveTextContent('Completed');

    mockUseOrderTracking.mockReturnValue({
      snapshot: {
        orderId: 'order-1',
        status: 'CANCELLED',
        assignedRiderId: null,
        riderOnline: false,
        riderLocation: null,
        restaurantLocation: null,
        deliveryLocation: null,
        eta: { etaMinutes: null, distanceKm: null, etaPhase: 'CANCELLED', method: null },
        updatedAt: '2026-12-23T18:40:00Z',
      },
      connectionState: 'completed',
      error: null,
      reconnect: vi.fn(),
    });

    rerender(
      <MemoryRouter initialEntries={['/orders/order-1/track']}>
        <Routes>
          <Route path="/orders/:orderId/track" element={<OrderTrackingPage />} />
        </Routes>
      </MemoryRouter>
    );
    expect(screen.getByText('Order cancelled')).toBeInTheDocument();
  });
});
