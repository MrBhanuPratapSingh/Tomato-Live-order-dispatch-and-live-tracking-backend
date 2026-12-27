import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import Layout from '../components/Layout.jsx';
import { clearRecentOrders, upsertRecentOrder } from '../utils/recentOrders.js';
import HomePage from './HomePage.jsx';
import OrdersPage from './OrdersPage.jsx';
import RidersPage from './RidersPage.jsx';
import SupportPage from './SupportPage.jsx';

const mockUseAuth = vi.fn();
const mockApiGet = vi.fn();
const mockApiPost = vi.fn();
const mockSearchAddresses = vi.fn();
const mockReverseGeocode = vi.fn();

vi.mock('../context/AuthContext.jsx', () => ({
  useAuth: () => mockUseAuth(),
}));

vi.mock('../api/client.js', () => ({
  API_BASE_URL: 'http://localhost:8080',
  apiClient: {
    get: (...args) => mockApiGet(...args),
    post: (...args) => mockApiPost(...args),
  },
}));

vi.mock('../utils/geocoding.js', async () => {
  const actual = await vi.importActual('../utils/geocoding.js');
  return {
    ...actual,
    searchAddresses: (...args) => mockSearchAddresses(...args),
    reverseGeocode: (...args) => mockReverseGeocode(...args),
  };
});

vi.mock('react-leaflet', () => ({
  MapContainer: ({ children }) => <div data-testid="mock-leaflet-map">{children}</div>,
  TileLayer: () => null,
  Circle: () => null,
  CircleMarker: () => null,
  Popup: ({ children }) => <div>{children}</div>,
  Marker: ({ position, children }) => (
    <div data-testid="mock-marker" data-position={position?.join(',')}>
      {children}
    </div>
  ),
  useMap: () => ({ setView: vi.fn(), getZoom: () => 5 }),
  useMapEvents: () => null,
}));

function renderApp(initialEntry) {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <Routes>
        <Route element={<Layout />}>
          <Route path="/" element={<HomePage />} />
          <Route path="/orders" element={<OrdersPage />} />
          <Route path="/riders" element={<RidersPage />} />
          <Route path="/support" element={<SupportPage />} />
          <Route path="/login" element={<div>Login View</div>} />
          <Route path="/tracking" element={<div>Tracking Hub View</div>} />
          <Route path="/orders/:orderId/track" element={<div>Order Map View</div>} />
        </Route>
      </Routes>
    </MemoryRouter>
  );
}

describe('Redesigned dashboard and operations pages', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    clearRecentOrders();
    mockSearchAddresses.mockResolvedValue([]);
    mockReverseGeocode.mockResolvedValue(null);
    mockApiGet.mockImplementation((url) => {
      if (url === '/api/health') {
        return Promise.resolve({ data: { status: 'UP' } });
      }
      return Promise.reject(new Error(`Unexpected GET ${url}`));
    });
  });

  it('renders honest KPI placeholders and empty recent orders without fake stats', async () => {
    mockUseAuth.mockReturnValue({
      isAuthenticated: false,
      user: null,
      logout: vi.fn(),
    });

    renderApp('/');

    expect(await screen.findByText(/Connected \(UP\)/i)).toBeInTheDocument();
    expect(screen.getByText('Active Orders')).toBeInTheDocument();
    expect(screen.getByText('Available Riders')).toBeInTheDocument();
    expect(screen.getByText('Pending Dispatches')).toBeInTheDocument();
    expect(screen.getByText('Delivered Orders')).toBeInTheDocument();
    expect(screen.getByText('No orders inspected yet')).toBeInTheDocument();
  });

  it('filters sidebar links according to authenticated role', async () => {
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-1', email: 'c@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });

    const { unmount } = renderApp('/');
    expect(await screen.findByTestId('sidebar-system-status')).toHaveTextContent('Online');
    expect(screen.getByRole('link', { name: 'Orders' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Support' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Riders' })).not.toBeInTheDocument();
    unmount();

    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'rider-1', email: 'r@example.com', role: 'RIDER' },
      logout: vi.fn(),
    });
    renderApp('/');
    expect(await screen.findByTestId('sidebar-system-status')).toHaveTextContent('Online');
    expect(screen.getByRole('link', { name: 'Riders' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Support' })).not.toBeInTheDocument();
  });

  it('looks up a real order via GET /api/orders/{id} and records it in recent orders', async () => {
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-1', email: 'c@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    mockApiGet.mockImplementation((url) => {
      if (url === '/api/health') {
        return Promise.resolve({ data: { status: 'UP' } });
      }
      if (url === '/api/orders/order-123') {
        return Promise.resolve({
          data: {
            orderId: 'order-123',
            customerId: 'cust-1',
            restaurantId: 'rest-1',
            status: 'PLACED',
            totalAmount: 299.0,
            deliveryAddress: 'Connaught Place',
            deliveryLatitude: 28.6315,
            deliveryLongitude: 77.2167,
            createdAt: '2026-12-24T08:00:00',
          },
        });
      }
      return Promise.reject(new Error(`Unexpected GET ${url}`));
    });

    renderApp('/orders');
    fireEvent.change(screen.getByLabelText('Order UUID'), { target: { value: 'order-123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Load Order' }));

    expect(await screen.findByText('Connaught Place')).toBeInTheDocument();
    // Shown in both the active order detail card and the recently accessed orders table.
    expect(screen.getAllByText('₹299.00')).toHaveLength(2);
    expect(mockApiGet).toHaveBeenCalledWith(
      '/api/orders/order-123',
      expect.objectContaining({ signal: expect.any(AbortSignal) })
    );
  });

  it('loads and accepts real pending dispatch offers for RIDER accounts', async () => {
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'rider-1', email: 'r@example.com', role: 'RIDER' },
      logout: vi.fn(),
    });
    mockApiGet.mockImplementation((url) => {
      if (url === '/api/health') {
        return Promise.resolve({ data: { status: 'UP' } });
      }
      if (url === '/api/riders/rider-1/offers') {
        return Promise.resolve({
          data: {
            offers: [{ offer_id: 'offer-9', order_id: 'order-7' }],
          },
        });
      }
      return Promise.reject(new Error(`Unexpected GET ${url}`));
    });
    mockApiPost.mockResolvedValue({ data: { status: 'ACCEPTED' } });

    renderApp('/riders');
    expect(await screen.findByText('Order: order-7')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Accept' }));

    await waitFor(() => {
      expect(mockApiPost).toHaveBeenCalledWith(
        '/api/riders/rider-1/offers/offer-9/accept',
        undefined,
        expect.objectContaining({ signal: expect.any(AbortSignal) })
      );
      expect(screen.getByText(/Offer accepted/i)).toBeInTheDocument();
    });
  });

  it('submits grounded questions to POST /api/support/ask and displays classification', async () => {
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-1', email: 'c@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    mockApiPost.mockResolvedValue({
      data: {
        orderId: 'order-42',
        answer: 'Your order is currently PLACED and payment is PENDING.',
        orderStatus: 'PLACED',
        paymentStatus: 'PENDING',
        etaMinutes: null,
        etaPhase: 'PREPARING',
        riderOnline: false,
        delayClassification: {
          reason: 'PAYMENT_PENDING',
          severity: 'MEDIUM',
          summary: 'Awaiting verified payment webhook.',
          evidence: ['paymentStatus=PENDING'],
        },
        toolsUsed: ['get_order_tracking_snapshot', 'get_order_payment_status'],
        answerSource: 'DETERMINISTIC',
        answeredAt: '2026-12-24T08:05:00Z',
      },
    });

    renderApp('/support');
    fireEvent.click(screen.getByRole('button', { name: 'Where is my order?' }));
    fireEvent.click(screen.getByRole('button', { name: 'Ask Support' }));

    expect(
      await screen.findByText('Your order is currently PLACED and payment is PENDING.')
    ).toBeInTheDocument();
    expect(screen.getByText('Source: DETERMINISTIC')).toBeInTheDocument();
    expect(screen.getByText('PAYMENT_PENDING')).toBeInTheDocument();
    expect(screen.getByText('get_order_payment_status')).toBeInTheDocument();
    expect(mockApiPost).toHaveBeenCalledWith(
      '/api/support/ask',
      {
        question: 'Where is my order?',
      },
      expect.objectContaining({ signal: expect.any(AbortSignal) })
    );
  });

  it('requires orderId for ADMIN on SupportPage and shows honest fleet message on RidersPage', async () => {
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'admin-1', email: 'a@example.com', role: 'ADMIN' },
      logout: vi.fn(),
    });

    const { unmount } = renderApp('/riders');
    expect(
      await screen.findByText('No fleet-wide rider list endpoint available')
    ).toBeInTheDocument();
    unmount();

    renderApp('/support');
    expect(await screen.findByText(/\(required for ADMIN\)/i)).toBeInTheDocument();
  });

  it('isolates recent orders across logout and account switching without losing original account data', async () => {
    upsertRecentOrder(
      { orderId: 'order-user-a-1234', status: 'PLACED', customerId: 'cust-a' },
      'cust-a'
    );
    upsertRecentOrder(
      { orderId: 'order-user-b-5678', status: 'DELIVERED', customerId: 'cust-b' },
      'cust-b'
    );

    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-a', email: 'a@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    const view = renderApp('/');
    expect(await screen.findByText(/order-user-a-1234/i)).toBeInTheDocument();
    expect(screen.queryByText(/order-user-b-5678/i)).not.toBeInTheDocument();

    // Simulate logout -> no recent order metadata visible.
    mockUseAuth.mockReturnValue({
      isAuthenticated: false,
      user: null,
      logout: vi.fn(),
    });
    view.rerender(
      <MemoryRouter initialEntries={['/']}>
        <Routes>
          <Route element={<Layout />}>
            <Route path="/" element={<HomePage />} />
          </Route>
        </Routes>
      </MemoryRouter>
    );
    await waitFor(() => {
      expect(screen.queryByText(/order-user-a-1234/i)).not.toBeInTheDocument();
      expect(screen.queryByText(/order-user-b-5678/i)).not.toBeInTheDocument();
      expect(screen.getByText('No orders inspected yet')).toBeInTheDocument();
    });

    // Simulate switching to User B -> only User B's order appears.
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-b', email: 'b@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    view.rerender(
      <MemoryRouter initialEntries={['/']}>
        <Routes>
          <Route element={<Layout />}>
            <Route path="/" element={<HomePage />} />
          </Route>
        </Routes>
      </MemoryRouter>
    );
    await waitFor(() => {
      expect(screen.getByText(/order-user-b-5678/i)).toBeInTheDocument();
      expect(screen.queryByText(/order-user-a-1234/i)).not.toBeInTheDocument();
    });

    // Switching back to User A preserves User A's legitimate recent order.
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-a', email: 'a@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    view.rerender(
      <MemoryRouter initialEntries={['/']}>
        <Routes>
          <Route element={<Layout />}>
            <Route path="/" element={<HomePage />} />
          </Route>
        </Routes>
      </MemoryRouter>
    );
    await waitFor(() => {
      expect(screen.getByText(/order-user-a-1234/i)).toBeInTheDocument();
      expect(screen.queryByText(/order-user-b-5678/i)).not.toBeInTheDocument();
    });
  });

  it('clears activeOrder and switches recentOrders when authenticated user changes on OrdersPage', async () => {
    upsertRecentOrder({ orderId: 'order-a-9999', status: 'PLACED', customerId: 'cust-a' }, 'cust-a');
    mockApiGet.mockImplementation((url) => {
      if (url === '/api/health') {
        return Promise.resolve({ data: { status: 'UP' } });
      }
      if (url === '/api/orders/order-a-9999') {
        return Promise.resolve({
          data: {
            orderId: 'order-a-9999',
            customerId: 'cust-a',
            restaurantId: 'rest-1',
            status: 'PLACED',
            totalAmount: 299.0,
            deliveryAddress: '123 Main St',
          },
        });
      }
      return Promise.reject(new Error(`Unexpected GET ${url}`));
    });

    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-a', email: 'a@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    const view = renderApp('/orders');
    fireEvent.change(screen.getByPlaceholderText(/enter order uuid/i), {
      target: { value: 'order-a-9999' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Load Order' }));
    expect(await screen.findByText('123 Main St')).toBeInTheDocument();

    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-b', email: 'b@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    view.rerender(
      <MemoryRouter initialEntries={['/orders']}>
        <Routes>
          <Route element={<Layout />}>
            <Route path="/orders" element={<OrdersPage />} />
          </Route>
        </Routes>
      </MemoryRouter>
    );
    await waitFor(() => {
      expect(screen.queryByText('123 Main St')).not.toBeInTheDocument();
      expect(screen.queryByText(/order-a-9999/i)).not.toBeInTheDocument();
    });
  });

  it('clears SupportPage fields/results and ignores late response when userId changes', async () => {
    let supportSignal;
    let resolveLateSupport;
    mockApiPost.mockImplementationOnce((_url, _body, config) => {
      supportSignal = config?.signal;
      return new Promise((resolve) => {
        resolveLateSupport = resolve;
      });
    });

    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-a', email: 'a@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    const view = renderApp('/support');
    fireEvent.change(screen.getByLabelText(/Order ID/i), { target: { value: 'order-a-1' } });
    fireEvent.change(screen.getByLabelText(/Question/i), { target: { value: 'Where is it?' } });
    fireEvent.click(screen.getByRole('button', { name: 'Ask Support' }));

    expect(supportSignal.aborted).toBe(false);

    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-b', email: 'b@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    view.rerender(
      <MemoryRouter initialEntries={['/support']}>
        <Routes>
          <Route element={<Layout />}>
            <Route path="/support" element={<SupportPage />} />
          </Route>
        </Routes>
      </MemoryRouter>
    );

    expect(supportSignal.aborted).toBe(true);
    expect(screen.getByLabelText(/Order ID/i).value).toBe('');
    expect(screen.getByLabelText(/Question/i).value).toBe('');

    // Resolving the old request must not leak User A's answer into User B's session.
    resolveLateSupport({
      data: {
        orderId: 'order-a-1',
        orderStatus: 'CANCELLED',
        paymentStatus: 'REFUND_PENDING',
        answerSource: 'DETERMINISTIC',
        answer: 'Secret answer for user A',
      },
    });
    await waitFor(() => {
      expect(screen.queryByText('Secret answer for user A')).not.toBeInTheDocument();
    });
    expect(window.localStorage.getItem('tomato_live_recent_orders:cust-b')).toBeNull();
  });

  it('ignores late OrdersPage lookup responses after account switch', async () => {
    let lookupSignal;
    let resolveLateLookup;
    mockApiGet.mockImplementation((url, config) => {
      if (url === '/api/health') {
        return Promise.resolve({ data: { status: 'UP' } });
      }
      if (url === '/api/restaurants') {
        return Promise.resolve({ data: [] });
      }
      if (url === '/api/orders/order-late-a') {
        lookupSignal = config?.signal;
        return new Promise((resolve) => {
          resolveLateLookup = resolve;
        });
      }
      return Promise.reject(new Error(`Unexpected GET ${url}`));
    });

    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-a', email: 'a@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    const view = renderApp('/orders');
    fireEvent.change(screen.getByPlaceholderText(/enter order uuid/i), {
      target: { value: 'order-late-a' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Load Order' }));
    expect(lookupSignal.aborted).toBe(false);

    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-b', email: 'b@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    view.rerender(
      <MemoryRouter initialEntries={['/orders']}>
        <Routes>
          <Route element={<Layout />}>
            <Route path="/orders" element={<OrdersPage />} />
          </Route>
        </Routes>
      </MemoryRouter>
    );

    expect(lookupSignal.aborted).toBe(true);
    resolveLateLookup({
      data: {
        orderId: 'order-late-a',
        customerId: 'cust-a',
        restaurantId: 'rest-1',
        status: 'PLACED',
        totalAmount: 199.0,
        deliveryAddress: 'User A Private Address',
      },
    });
    await waitFor(() => {
      expect(screen.queryByText('User A Private Address')).not.toBeInTheDocument();
    });
    expect(window.localStorage.getItem('tomato_live_recent_orders:cust-b')).toBeNull();
  });

  it('renders REFUND_PENDING badge with dedicated rose styling and spaced label', async () => {
    mockApiPost.mockResolvedValue({
      data: {
        orderId: 'order-refund-1',
        orderStatus: 'CANCELLED',
        paymentStatus: 'REFUND_PENDING',
        answerSource: 'DETERMINISTIC',
        answer: 'Order cancelled; refund pending.',
      },
    });
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-a', email: 'a@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });

    renderApp('/support');
    fireEvent.click(screen.getByRole('button', { name: 'What is my payment status?' }));
    fireEvent.click(screen.getByRole('button', { name: 'Ask Support' }));

    const badge = await screen.findByText('REFUND PENDING');
    expect(badge).toHaveClass('bg-rose-50', 'text-rose-700', 'border-rose-200');
  });

  it('clears all OrdersPage form and location selector fields when authenticated user changes', async () => {
    mockApiGet.mockImplementation((url) => {
      if (url === '/api/restaurants') {
        return Promise.resolve({
          data: [
            { id: 'rest-user-a', name: 'Spice Hub', locationConfigured: true, latitude: 28.63, longitude: 77.21 },
          ],
        });
      }
      return Promise.resolve({ data: { status: 'UP' } });
    });
    mockSearchAddresses.mockResolvedValueOnce([
      {
        id: 'addr-a',
        displayName: 'Private Road 42, New Delhi',
        latitude: 28.6315,
        longitude: 77.2167,
      },
    ]);
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-a', email: 'a@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });

    const view = renderApp('/orders');

    await screen.findByRole('option', { name: 'Spice Hub' });
    fireEvent.change(screen.getByLabelText('Order UUID'), { target: { value: 'order-user-a' } });
    fireEvent.change(screen.getByLabelText('Restaurant'), { target: { value: 'rest-user-a' } });
    fireEvent.change(screen.getByLabelText('Total Amount'), { target: { value: '350.50' } });
    fireEvent.change(screen.getByLabelText('Search Delivery Address'), {
      target: { value: 'Private Road' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    fireEvent.click(await screen.findByRole('option', { name: /Private Road 42, New Delhi/i }));

    expect(screen.getByLabelText('Order UUID').value).toBe('order-user-a');
    expect(screen.getByLabelText('Restaurant').value).toBe('rest-user-a');
    expect(screen.getByLabelText('Total Amount').value).toBe('350.50');
    expect(screen.getByLabelText('Delivery Address').value).toBe('Private Road 42, New Delhi');
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('28.631500, 77.216700');

    // Switch to another CUSTOMER account without unmounting OrdersPage.
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-b', email: 'b@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });
    view.rerender(
      <MemoryRouter initialEntries={['/orders']}>
        <Routes>
          <Route element={<Layout />}>
            <Route path="/orders" element={<OrdersPage />} />
          </Route>
        </Routes>
      </MemoryRouter>
    );

    await waitFor(() => {
      expect(screen.getByLabelText('Order UUID').value).toBe('');
      expect(screen.getByLabelText('Restaurant').value).toBe('');
      expect(screen.getByLabelText('Total Amount').value).toBe('');
      expect(screen.getByLabelText('Search Delivery Address').value).toBe('');
      expect(screen.getByLabelText('Delivery Address').value).toBe('');
      expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('Not selected yet');
    });
  });

  it('shows empty and error/retry states for restaurant selector', async () => {
    let attempts = 0;
    mockApiGet.mockImplementation((url) => {
      if (url === '/api/restaurants') {
        attempts += 1;
        if (attempts === 1) {
          return Promise.reject({ response: { status: 503, data: { message: 'Service unavailable' } } });
        }
        return Promise.resolve({ data: [] });
      }
      return Promise.resolve({ data: { status: 'UP' } });
    });
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-1', email: 'c@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });

    renderApp('/orders');

    expect(await screen.findByText('Service unavailable')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Place Order' })).toBeDisabled();

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText(/No restaurants are currently registered/i)).toBeInTheDocument();
    expect(screen.getByLabelText('Restaurant')).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Place Order' })).toBeDisabled();
  });

  it('requires confirmed delivery location and posts exact POST /api/orders payload with Idempotency-Key', async () => {
    mockApiGet.mockImplementation((url) => {
      if (url === '/api/restaurants') {
        return Promise.resolve({
          data: [
            { id: 'rest-123', name: 'Ramu', locationConfigured: false, latitude: null, longitude: null },
          ],
        });
      }
      return Promise.resolve({ data: { status: 'UP' } });
    });
    mockSearchAddresses.mockResolvedValueOnce([
      {
        id: 'cp-1',
        displayName: 'Connaught Place, New Delhi, 110001',
        latitude: 28.6315,
        longitude: 77.2167,
      },
    ]);
    mockApiPost.mockResolvedValueOnce({
      data: {
        orderId: 'order-created-1',
        customerId: 'cust-1',
        restaurantId: 'rest-123',
        status: 'PLACED',
        totalAmount: 425.5,
        deliveryAddress: 'Connaught Place, New Delhi, 110001',
        deliveryLatitude: 28.6315,
        deliveryLongitude: 77.2167,
        createdAt: '2026-12-25T10:00:00Z',
      },
    });
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'cust-1', email: 'c@example.com', role: 'CUSTOMER' },
      logout: vi.fn(),
    });

    renderApp('/orders');

    expect(screen.queryByLabelText('Delivery Latitude')).not.toBeInTheDocument();
    expect(screen.queryByLabelText('Delivery Longitude')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Place Order' })).toBeDisabled();

    await screen.findByRole('option', { name: /Ramu/i });
    fireEvent.change(screen.getByLabelText('Restaurant'), { target: { value: 'rest-123' } });
    fireEvent.change(screen.getByLabelText('Total Amount'), { target: { value: '425.50' } });

    fireEvent.change(screen.getByLabelText('Search Delivery Address'), {
      target: { value: 'Connaught Place' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    fireEvent.click(
      await screen.findByRole('option', { name: /Connaught Place, New Delhi, 110001/i })
    );

    // Still disabled until customer explicitly verifies entrance pin and confirms.
    expect(screen.getByRole('button', { name: 'Confirm Delivery Location' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Place Order' })).toBeDisabled();

    fireEvent.click(screen.getByRole('checkbox', { name: /I confirm this map pin/i }));
    fireEvent.click(screen.getByRole('button', { name: 'Confirm Delivery Location' }));
    expect(await screen.findByText('Delivery location confirmed')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Place Order' })).toBeEnabled();

    fireEvent.click(screen.getByRole('button', { name: 'Place Order' }));

    await waitFor(() => {
      expect(mockApiPost).toHaveBeenCalledWith(
        '/api/orders',
        {
          restaurantId: 'rest-123',
          totalAmount: 425.5,
          deliveryAddress: 'Connaught Place, New Delhi, 110001',
          deliveryLatitude: 28.6315,
          deliveryLongitude: 77.2167,
        },
        expect.objectContaining({
          headers: {
            'Idempotency-Key': expect.any(String),
          },
          signal: expect.any(AbortSignal),
        })
      );
    });

    const idempotencyKey = mockApiPost.mock.calls[0][2].headers['Idempotency-Key'];
    expect(idempotencyKey.length).toBeGreaterThan(8);
    expect(
      await screen.findByText(/Order placed successfully with status PLACED/i)
    ).toBeInTheDocument();
    expect(screen.getByTestId('selected-coordinates')).toHaveTextContent('Not selected yet');
    expect(screen.getByRole('button', { name: 'Place Order' })).toBeDisabled();
  });
});
