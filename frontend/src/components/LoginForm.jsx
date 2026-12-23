import { useState } from 'react';
import { useAuth } from '../context/AuthContext.jsx';

export default function LoginForm({
  heading = 'Sign in to track your order',
  notice = null,
  onSuccess = null,
}) {
  const { login, authNotice, clearAuthNotice } = useAuth();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState(null);

  const displayNotice = notice || authNotice;

  const handleSubmit = async (e) => {
    e.preventDefault();
    setError(null);
    clearAuthNotice();
    if (!email.trim() || !password) {
      setError('Please enter both your email and password.');
      return;
    }

    setSubmitting(true);
    try {
      const nextSession = await login(email, password);
      onSuccess?.(nextSession);
    } catch (err) {
      const serverMessage = err?.response?.data?.message;
      setError(serverMessage || 'Sign in failed. Please check your credentials.');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="mx-auto max-w-md rounded-2xl border border-slate-800 bg-slate-900/70 p-6 shadow-xl">
      <h1 className="text-xl font-semibold text-white">{heading}</h1>
      <p className="mt-1 text-sm text-slate-400">
        Sign in with the customer or admin account associated with this order.
      </p>

      {displayNotice ? (
        <div className="mt-4 rounded-lg border border-amber-700/60 bg-amber-950/60 px-3 py-2 text-sm text-amber-200">
          {displayNotice}
        </div>
      ) : null}

      {error ? (
        <div
          role="alert"
          className="mt-4 rounded-lg border border-rose-700/60 bg-rose-950/60 px-3 py-2 text-sm text-rose-200"
        >
          {error}
        </div>
      ) : null}

      <form onSubmit={handleSubmit} className="mt-5 space-y-4">
        <div>
          <label htmlFor="login-email" className="block text-xs font-medium text-slate-300">
            Email
          </label>
          <input
            id="login-email"
            type="email"
            autoComplete="email"
            required
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            placeholder="customer@example.com"
            className="mt-1.5 w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-white placeholder-slate-500 focus:border-rose-500 focus:outline-none focus:ring-1 focus:ring-rose-500"
          />
        </div>

        <div>
          <label htmlFor="login-password" className="block text-xs font-medium text-slate-300">
            Password
          </label>
          <input
            id="login-password"
            type="password"
            autoComplete="current-password"
            required
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            placeholder="Enter password"
            className="mt-1.5 w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-white placeholder-slate-500 focus:border-rose-500 focus:outline-none focus:ring-1 focus:ring-rose-500"
          />
        </div>

        <button
          type="submit"
          disabled={submitting}
          className="w-full rounded-lg bg-rose-600 px-4 py-2.5 text-sm font-semibold text-white transition hover:bg-rose-500 disabled:cursor-not-allowed disabled:opacity-60"
        >
          {submitting ? 'Signing in...' : 'Sign in'}
        </button>
      </form>
    </div>
  );
}
