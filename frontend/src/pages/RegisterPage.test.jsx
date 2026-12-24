import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import LoginPage from './LoginPage.jsx';
import RegisterPage from './RegisterPage.jsx';

const mockUseAuth = vi.fn();
const mockApiPost = vi.fn();

vi.mock('../context/AuthContext.jsx', () => ({
  useAuth: () => mockUseAuth(),
}));

vi.mock('../api/client.js', () => ({
  API_BASE_URL: 'http://localhost:8080',
  apiClient: {
    post: (...args) => mockApiPost(...args),
  },
}));

function renderAuthRoutes(initialEntry = '/register') {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <Routes>
        <Route path="/" element={<div>Dashboard View</div>} />
        <Route path="/login" element={<LoginPage />} />
        <Route path="/register" element={<RegisterPage />} />
      </Routes>
    </MemoryRouter>
  );
}

describe('Registration flow and validation', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockUseAuth.mockReturnValue({
      isAuthenticated: false,
      user: null,
      login: vi.fn(),
      logout: vi.fn(),
      authNotice: null,
      clearAuthNotice: vi.fn(),
    });
  });

  it('navigates from Login page to Register page via Create Account link', async () => {
    renderAuthRoutes('/login');

    const createLink = screen.getByRole('link', { name: 'Create Account' });
    expect(createLink).toHaveAttribute('href', '/register');
    fireEvent.click(createLink);

    expect(await screen.findByRole('heading', { name: 'Create Account' })).toBeInTheDocument();
  });

  it('renders only CUSTOMER, RESTAURANT, and RIDER in role dropdown and excludes ADMIN', () => {
    renderAuthRoutes('/register');

    const roleSelect = screen.getByLabelText('Role');
    const optionValues = Array.from(roleSelect.querySelectorAll('option')).map((opt) => opt.value);

    expect(optionValues).toEqual(['CUSTOMER', 'RESTAURANT', 'RIDER']);
    expect(optionValues).not.toContain('ADMIN');
    expect(screen.queryByRole('option', { name: /admin/i })).not.toBeInTheDocument();
  });

  it('validates required fields, email format, password length, and password confirmation', async () => {
    renderAuthRoutes('/register');

    fireEvent.click(screen.getByRole('button', { name: 'Create Account' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Full name is required.');

    fireEvent.change(screen.getByLabelText('Full Name'), { target: { value: 'Ravi Kumar' } });
    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'not-an-email' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create Account' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Please enter a valid email address.');

    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'ravi@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'short' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create Account' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Password must be at least 8 characters long.'
    );

    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'StrongPass123!' } });
    fireEvent.change(screen.getByLabelText('Confirm Password'), {
      target: { value: 'DifferentPass123!' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Create Account' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Passwords do not match.');

    expect(mockApiPost).not.toHaveBeenCalled();
  });

  it('submits valid RIDER registration and redirects to /login with notice', async () => {
    mockApiPost.mockResolvedValue({
      data: {
        userId: 'rider-new',
        role: 'RIDER',
        email: 'ravi@example.com',
      },
    });

    renderAuthRoutes('/register');

    fireEvent.change(screen.getByLabelText('Full Name'), { target: { value: '  Ravi Kumar  ' } });
    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'ravi@example.com' } });
    fireEvent.change(screen.getByLabelText('Role'), { target: { value: 'RIDER' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'StrongPass123!' } });
    fireEvent.change(screen.getByLabelText('Confirm Password'), {
      target: { value: 'StrongPass123!' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Create Account' }));

    await waitFor(() => {
      expect(mockApiPost).toHaveBeenCalledWith('/api/auth/register', {
        name: 'Ravi Kumar',
        email: 'ravi@example.com',
        password: 'StrongPass123!',
        role: 'RIDER',
      });
      expect(screen.getByRole('heading', { name: 'Sign in to Tomato Live' })).toBeInTheDocument();
      expect(
        screen.getByText(/Account created successfully as RIDER\. Please sign in\./i)
      ).toBeInTheDocument();
    });
  });

  it('displays the role returned by the backend even if it differs from the selected form value', async () => {
    mockApiPost.mockResolvedValue({
      data: {
        userId: 'user-actual',
        role: 'CUSTOMER',
        email: 'ravi@example.com',
      },
    });

    renderAuthRoutes('/register');

    fireEvent.change(screen.getByLabelText('Full Name'), { target: { value: 'Ravi Kumar' } });
    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'ravi@example.com' } });
    fireEvent.change(screen.getByLabelText('Role'), { target: { value: 'RIDER' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'StrongPass123!' } });
    fireEvent.change(screen.getByLabelText('Confirm Password'), {
      target: { value: 'StrongPass123!' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Create Account' }));

    await waitFor(() => {
      expect(screen.getByRole('heading', { name: 'Sign in to Tomato Live' })).toBeInTheDocument();
      expect(
        screen.getByText('Account created successfully as CUSTOMER. Please sign in.')
      ).toBeInTheDocument();
    });
    expect(screen.queryByText(/as RIDER/i)).not.toBeInTheDocument();
  });

  it('displays a neutral success message when the backend response omits role', async () => {
    mockApiPost.mockResolvedValue({
      data: {
        userId: 'user-no-role',
        email: 'ravi@example.com',
      },
    });

    renderAuthRoutes('/register');

    fireEvent.change(screen.getByLabelText('Full Name'), { target: { value: 'Ravi Kumar' } });
    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'ravi@example.com' } });
    fireEvent.change(screen.getByLabelText('Role'), { target: { value: 'RIDER' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'StrongPass123!' } });
    fireEvent.change(screen.getByLabelText('Confirm Password'), {
      target: { value: 'StrongPass123!' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Create Account' }));

    await waitFor(() => {
      expect(
        screen.getByText('Account created successfully. Please sign in.')
      ).toBeInTheDocument();
    });
    expect(screen.queryByText(/as RIDER/i)).not.toBeInTheDocument();
  });

  it('displays backend error messages cleanly when registration fails', async () => {
    mockApiPost.mockRejectedValue({
      response: {
        status: 409,
        data: {
          message: "An account with email 'ravi@example.com' already exists.",
        },
      },
    });

    renderAuthRoutes('/register');

    fireEvent.change(screen.getByLabelText('Full Name'), { target: { value: 'Ravi Kumar' } });
    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'ravi@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'StrongPass123!' } });
    fireEvent.change(screen.getByLabelText('Confirm Password'), {
      target: { value: 'StrongPass123!' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Create Account' }));

    expect(await screen.findByRole('alert')).toHaveTextContent(
      "An account with email 'ravi@example.com' already exists."
    );
  });
});
