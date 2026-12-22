import { useCallback, useEffect, useState } from 'react';
import { API_BASE_URL, apiClient } from '../api/client.js';

const STACK_ITEMS = [
  {
    name: 'Backend API',
    detail: 'Java 17 · Spring Boot 3.x · Modular Monolith',
  },
  {
    name: 'Data & Geospatial',
    detail: 'PostgreSQL 16 + PostGIS · Spring Data JPA · Hibernate Spatial',
  },
  {
    name: 'Caching & Messaging',
    detail: 'Redis 7 · RabbitMQ 3.13 (AMQP + Management UI)',
  },
  {
    name: 'Frontend Client',
    detail: 'React · Vite · Tailwind CSS · React Router · Axios',
  },
];

export default function HomePage() {
  const [health, setHealth] = useState(null);
  const [error, setError] = useState(null);
  const [loading, setLoading] = useState(true);

  const checkHealth = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const response = await apiClient.get('/api/health');
      setHealth(response.data);
    } catch (err) {
      setHealth(null);
      setError(err.message || 'Unable to reach backend API');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    checkHealth();
  }, [checkHealth]);

  return (
    <div className="space-y-8">
      <section className="space-y-3">
        <h1 className="text-3xl font-bold tracking-tight text-white sm:text-4xl">
          Order Dispatch &amp; Live Tracking
        </h1>
        <p className="max-w-2xl text-slate-400">
          Phase 1 sets up the modular monolith foundation, infrastructure services,
          API documentation, and frontend shell. Domain modules (auth, orders,
          payments, dispatch, live tracking, and AI) will be added in later phases.
        </p>
      </section>

      <section className="rounded-xl border border-slate-800 bg-slate-900/60 p-6">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div className="space-y-1">
            <h2 className="text-lg font-semibold text-white">Backend Health Check</h2>
            <p className="text-sm text-slate-400">
              Calling{' '}
              <code className="rounded bg-slate-800 px-1.5 py-0.5 text-xs text-slate-200">
                GET {API_BASE_URL}/api/health
              </code>
            </p>
          </div>
          <button
            type="button"
            onClick={checkHealth}
            disabled={loading}
            className="rounded-lg bg-rose-600 px-4 py-2 text-sm font-medium text-white transition hover:bg-rose-500 disabled:cursor-not-allowed disabled:opacity-60"
          >
            {loading ? 'Checking...' : 'Recheck API'}
          </button>
        </div>

        <div className="mt-5">
          {loading ? (
            <p className="text-sm text-slate-400">Checking backend connectivity...</p>
          ) : health ? (
            <div className="space-y-3">
              <div className="inline-flex items-center gap-2 rounded-full border border-emerald-700/60 bg-emerald-950/60 px-3 py-1 text-xs font-medium text-emerald-300">
                <span className="h-2 w-2 rounded-full bg-emerald-400" />
                Connected ({health.status})
              </div>
              <pre className="overflow-x-auto rounded-lg border border-slate-800 bg-slate-950 p-4 text-xs text-slate-300">
                {JSON.stringify(health, null, 2)}
              </pre>
            </div>
          ) : (
            <div className="space-y-2">
              <div className="inline-flex items-center gap-2 rounded-full border border-amber-700/60 bg-amber-950/60 px-3 py-1 text-xs font-medium text-amber-300">
                <span className="h-2 w-2 rounded-full bg-amber-400" />
                Backend Offline / Unreachable
              </div>
              <p className="text-sm text-slate-400">{error}</p>
            </div>
          )}
        </div>
      </section>

      <section className="grid gap-4 sm:grid-cols-2">
        {STACK_ITEMS.map((item) => (
          <div
            key={item.name}
            className="rounded-xl border border-slate-800 bg-slate-900/40 p-5"
          >
            <h3 className="font-semibold text-white">{item.name}</h3>
            <p className="mt-1 text-sm text-slate-400">{item.detail}</p>
          </div>
        ))}
      </section>

      <section className="rounded-xl border border-slate-800 bg-slate-900/40 p-5 text-sm text-slate-400">
        API Docs (when backend is running):{' '}
        <a
          href={`${API_BASE_URL}/docs`}
          target="_blank"
          rel="noreferrer"
          className="font-medium text-rose-400 underline underline-offset-4 hover:text-rose-300"
        >
          {API_BASE_URL}/docs
        </a>
      </section>
    </div>
  );
}
