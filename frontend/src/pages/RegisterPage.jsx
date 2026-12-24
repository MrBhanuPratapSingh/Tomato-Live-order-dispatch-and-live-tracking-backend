import { useState } from 'react';
import { Link, Navigate, useNavigate } from 'react-router-dom';
import { apiClient } from '../api/client.js';
import { AlertIcon, BrandMark, ShieldIcon, SupportIcon, TrackingIcon } from '../components/Icons.jsx';
import { useAuth } from '../context/AuthContext.jsx';

const ALLOWED_ROLES = [
  { value: 'CUSTOMER', label: 'Customer — place & track orders' },
  { value: 'RESTAURANT', label: 'Restaurant — manage pickup & dispatch' },
  { value: 'RIDER', label: 'Rider — accept offers & share live GPS' },
];

const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

const HIGHLIGHTS = [
  {
    icon: TrackingIcon,
    title: 'Live Tracking & Dispatch',
    detail: 'Real-time SSE updates, Leaflet maps, and automated rider assignment.',
  },
  {
    icon: ShieldIcon,
    title: 'Strict Role Isolation',
    detail: 'Choose CUSTOMER, RESTAURANT, or RIDER. Administrative access cannot be self-assigned.',
  },
  {
    icon: SupportIcon,
    title: 'Instant Account Access',
    detail: 'Accounts are persisted in PostgreSQL with BCrypt password hashing.',
  },
];

export default function RegisterPage() {
  const { isAuthenticated } = useAuth();
  const navigate = useNavigate();

  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [role, setRole] = useState('CUSTOMER');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState(null);

  if (isAuthenticated) {
    return <Navigate to="/" replace />;
  }

  const handleSubmit = async (e) => {
    e.preventDefault();
    setError(null);

    const trimmedName = name.trim();
    const trimmedEmail = email.trim();

    if (!trimmedName) {
      setError('Full name is required.');
      return;
    }
    if (!trimmedEmail || !EMAIL_PATTERN.test(trimmedEmail)) {
      setError('Please enter a valid email address.');
      return;
    }
    if (password.length < 8) {
      setError('Password must be at least 8 characters long.');
      return;
    }
    if (password !== confirmPassword) {
      setError('Passwords do not match.');
      return;
    }
    if (!ALLOWED_ROLES.some((option) => option.value === role)) {
      setError('Please select a valid account role.');
      return;
    }

    setSubmitting(true);
    try {
      const response = await apiClient.post('/api/auth/register', {
        name: trimmedName,
        email: trimmedEmail,
        password,
        role,
      });
      const persistedRole =
        typeof response?.data?.role === 'string' && response.data.role.trim()
          ? response.data.role.trim()
          : null;
      const notice = persistedRole
        ? `Account created successfully as ${persistedRole}. Please sign in.`
        : 'Account created successfully. Please sign in.';
      navigate('/login', {
        replace: true,
        state: {
          notice,
        },
      });
    } catch (err) {
      const serverMessage = err?.response?.data?.message;
      setError(serverMessage || 'Registration failed. Please check your details and try again.');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="mx-auto max-w-5xl py-4 sm:py-8">
      <div className="mb-6">
        <Link to="/" className="text-xs font-semibold text-red-600 transition hover:text-red-700">
          &larr; Back to Dashboard
        </Link>
      </div>

      <div className="grid items-center gap-8 lg:grid-cols-2 lg:gap-12">
        <div className="hidden space-y-6 lg:block">
          <div className="inline-flex items-center gap-2 rounded-full border border-red-200 bg-red-50 px-3 py-1 text-xs font-semibold text-red-700">
            <span className="h-2 w-2 rounded-full bg-red-600" />
            Create Your Account
          </div>
          <h2 className="text-3xl font-bold tracking-tight text-slate-900">
            Join Tomato Live as a customer, restaurant, or rider.
          </h2>
          <p className="text-sm leading-relaxed text-slate-600">
            Register securely with your role to access live tracking, dispatch offers, or order
            management. Passwords are hashed with BCrypt before storage.
          </p>

          <ul className="space-y-4 pt-2">
            {HIGHLIGHTS.map(({ icon: Icon, title, detail }) => (
              <li key={title} className="flex items-start gap-3">
                <span className="mt-0.5 inline-flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-slate-200 bg-white text-red-600 shadow-xs">
                  <Icon className="h-4 w-4" />
                </span>
                <div>
                  <div className="text-sm font-semibold text-slate-900">{title}</div>
                  <div className="text-xs leading-relaxed text-slate-500">{detail}</div>
                </div>
              </li>
            ))}
          </ul>
        </div>

        <div className="mx-auto w-full max-w-md rounded-2xl border border-slate-200 bg-white p-7 shadow-sm sm:p-8">
          <div className="flex items-center gap-3">
            <BrandMark className="h-9 w-9" />
            <div>
              <h1 className="text-lg font-bold tracking-tight text-slate-900">Create Account</h1>
              <p className="text-xs text-slate-500">Tomato Live Dispatch &amp; Tracking</p>
            </div>
          </div>

          {error ? (
            <div
              role="alert"
              className="mt-4 flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-3.5 py-2.5 text-sm text-red-700"
            >
              <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
              <span>{error}</span>
            </div>
          ) : null}

          <form onSubmit={handleSubmit} noValidate className="mt-6 space-y-4">
            <div>
              <label htmlFor="register-name" className="block text-xs font-semibold text-slate-700">
                Full Name
              </label>
              <input
                id="register-name"
                type="text"
                autoComplete="name"
                required
                value={name}
                onChange={(e) => setName(e.target.value)}
                placeholder="Alex Rivera"
                className="mt-1.5 w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm text-slate-900 placeholder-slate-400 transition focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
              />
            </div>

            <div>
              <label htmlFor="register-email" className="block text-xs font-semibold text-slate-700">
                Email
              </label>
              <input
                id="register-email"
                type="email"
                autoComplete="email"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="you@example.com"
                className="mt-1.5 w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm text-slate-900 placeholder-slate-400 transition focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
              />
            </div>

            <div>
              <label htmlFor="register-role" className="block text-xs font-semibold text-slate-700">
                Role
              </label>
              <select
                id="register-role"
                value={role}
                onChange={(e) => setRole(e.target.value)}
                className="mt-1.5 w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm text-slate-900 transition focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
              >
                {ALLOWED_ROLES.map((option) => (
                  <option key={option.value} value={option.value}>
                    {option.label}
                  </option>
                ))}
              </select>
            </div>

            <div>
              <label
                htmlFor="register-password"
                className="block text-xs font-semibold text-slate-700"
              >
                Password
              </label>
              <input
                id="register-password"
                type="password"
                autoComplete="new-password"
                required
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="At least 8 characters"
                className="mt-1.5 w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm text-slate-900 placeholder-slate-400 transition focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
              />
            </div>

            <div>
              <label
                htmlFor="register-confirm-password"
                className="block text-xs font-semibold text-slate-700"
              >
                Confirm Password
              </label>
              <input
                id="register-confirm-password"
                type="password"
                autoComplete="new-password"
                required
                value={confirmPassword}
                onChange={(e) => setConfirmPassword(e.target.value)}
                placeholder="Re-enter password"
                className="mt-1.5 w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm text-slate-900 placeholder-slate-400 transition focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
              />
            </div>

            <button
              type="submit"
              disabled={submitting}
              className="w-full rounded-xl bg-red-600 px-4 py-2.5 text-sm font-semibold text-white shadow-xs transition hover:bg-red-700 disabled:cursor-not-allowed disabled:opacity-60"
            >
              {submitting ? 'Creating account...' : 'Create Account'}
            </button>
          </form>

          <p className="mt-5 text-center text-xs text-slate-600">
            Already have an account?{' '}
            <Link to="/login" className="font-semibold text-red-600 hover:text-red-700">
              Sign in
            </Link>
          </p>
        </div>
      </div>
    </div>
  );
}
