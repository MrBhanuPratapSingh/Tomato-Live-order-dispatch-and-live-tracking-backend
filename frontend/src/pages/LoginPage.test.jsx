import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import Layout from '../components/Layout.jsx';
import HomePage from './HomePage.jsx';
import LoginPage from './LoginPage.jsx';

const mockUseAuth = vi.fn();
const mockApiGet = vi.fn();

vi.mock('../context/AuthContext.jsx', () => ({
  useAuth: () => mockUseAuth(),
}));

vi.mock('../api/client.js', () => ({
  API_BASE_URL: 'http://localhost:8080',
  apiClient: {
    get: (...args) => mockApiGet(...args),
  },
}));

function renderWithRoutes(initialEntry) {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <Routes>
        <Route element={<Layout />}>
          <Route path="/" element={<HomePage />} />
          <Route path="/login" element={<LoginPage />} />
          <Route path="/orders/:orderId/track" element={<div>Tracking View</div>} />
        </Route>
      </Routes>
    </MemoryRouter>
  );
}

describe('Login navigation and routes', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockApiGet.mockResolvedValue({ data: { status: 'UP' } });
  });

  it('shows Sign in link in Layout when logged out and navigates to /login', async () => {
    mockUseAuth.mockReturnValue({
      isAuthenticated: false,
      user: null,
      login: vi.fn(),
      logout: vi.fn(),
      authNotice: null,
      clearAuthNotice: vi.fn(),
    });

    renderWithRoutes('/');

    const signInLink = screen.getByRole('link', { name: 'Sign in' });
    expect(signInLink).toHaveAttribute('href', '/login');
    expect(screen.queryByText(/Phase 1 sets up/i)).not.toBeInTheDocument();
    expect(screen.getByText(/Server-Sent Events/i)).toBeInTheDocument();

    fireEvent.click(signInLink);
    expect(await screen.findByRole('heading', { name: 'Sign in to Tomato Live' })).toBeInTheDocument();
  });

  it('shows user email, role, and Sign out button in Layout when authenticated', async () => {
    const logout = vi.fn();
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { email: 'customer@example.com', role: 'CUSTOMER' },
      login: vi.fn(),
      logout,
      authNotice: null,
      clearAuthNotice: vi.fn(),
    });

    renderWithRoutes('/');

    expect(screen.getByText(/customer@example\.com/)).toBeInTheDocument();
    expect(screen.getByText('CUSTOMER')).toBeInTheDocument();
    const signOutButton = screen.getByRole('button', { name: 'Sign out' });
    fireEvent.click(signOutButton);
    expect(logout).toHaveBeenCalledTimes(1);
    expect(screen.queryByRole('link', { name: 'Sign in' })).not.toBeInTheDocument();
  });

  it('navigates to homepage after login when no redirect destination is provided', async () => {
    const login = vi.fn().mockResolvedValue({ accessToken: 'jwt', role: 'CUSTOMER' });
    mockUseAuth.mockReturnValue({
      isAuthenticated: false,
      user: null,
      login,
      logout: vi.fn(),
      authNotice: null,
      clearAuthNotice: vi.fn(),
    });

    renderWithRoutes('/login');

    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'customer@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    await waitFor(() => {
      expect(login).toHaveBeenCalledWith('customer@example.com', 'secret123');
      expect(screen.getByRole('heading', { name: /Order Dispatch & Live Tracking/i })).toBeInTheDocument();
    });
  });

  it('navigates to intended order tracking destination after login', async () => {
    const login = vi.fn().mockResolvedValue({ accessToken: 'jwt', role: 'CUSTOMER' });
    mockUseAuth.mockReturnValue({
      isAuthenticated: false,
      user: null,
      login,
      logout: vi.fn(),
      authNotice: null,
      clearAuthNotice: vi.fn(),
    });

    renderWithRoutes({
      pathname: '/login',
      state: { from: '/orders/order-42/track' },
    });

    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'customer@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(await screen.findByText('Tracking View')).toBeInTheDocument();
  });

  it('ignores unsafe external redirect targets and falls back to homepage', async () => {
    const login = vi.fn().mockResolvedValue({ accessToken: 'jwt', role: 'CUSTOMER' });
    mockUseAuth.mockReturnValue({
      isAuthenticated: false,
      user: null,
      login,
      logout: vi.fn(),
      authNotice: null,
      clearAuthNotice: vi.fn(),
    });

    renderWithRoutes('/login?redirect=//evil.example/steal');

    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'customer@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(await screen.findByRole('heading', { name: /Order Dispatch & Live Tracking/i })).toBeInTheDocument();
  });

  it.each([
    '/login?redirect=/\\evil.example/steal',
    '/login?redirect=/register',
    '/login?redirect=/login/nested',
  ])('rejects unsafe redirect target %s and falls back to homepage', async (entry) => {
    const login = vi.fn().mockResolvedValue({ accessToken: 'jwt', role: 'CUSTOMER' });
    mockUseAuth.mockReturnValue({
      isAuthenticated: false,
      user: null,
      login,
      logout: vi.fn(),
      authNotice: null,
      clearAuthNotice: vi.fn(),
    });

    renderWithRoutes(entry);

    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'customer@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(await screen.findByRole('heading', { name: /Order Dispatch & Live Tracking/i })).toBeInTheDocument();
  });

  it('redirects already-authenticated users away from /login', async () => {
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { email: 'admin@example.com', role: 'ADMIN' },
      login: vi.fn(),
      logout: vi.fn(),
      authNotice: null,
      clearAuthNotice: vi.fn(),
    });

    renderWithRoutes({
      pathname: '/login',
      state: { from: '/orders/order-99/track' },
    });

    expect(await screen.findByText('Tracking View')).toBeInTheDocument();
  });
});
