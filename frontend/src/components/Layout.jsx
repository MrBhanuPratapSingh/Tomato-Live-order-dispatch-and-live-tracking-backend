import { Link, Outlet } from 'react-router-dom';
import { useAuth } from '../context/AuthContext.jsx';

export default function Layout() {
  const { isAuthenticated, user, logout } = useAuth();

  return (
    <div className="min-h-screen flex flex-col bg-slate-950 text-slate-100">
      <header className="border-b border-slate-800 bg-slate-900/70 backdrop-blur">
        <div className="mx-auto flex max-w-5xl items-center justify-between gap-4 px-6 py-4">
          <Link to="/" className="flex items-center gap-2 font-semibold tracking-tight">
            <span className="inline-block h-3 w-3 rounded-full bg-rose-500" />
            <span>Tomato Live</span>
          </Link>

          <div className="flex items-center gap-3">
            {isAuthenticated && user ? (
              <>
                <span className="hidden text-xs text-slate-300 sm:inline">
                  {user.email}{' '}
                  <span className="rounded bg-slate-800 px-1.5 py-0.5 text-[10px] font-medium text-slate-400">
                    {user.role}
                  </span>
                </span>
                <button
                  type="button"
                  onClick={() => logout()}
                  className="rounded-lg border border-slate-700 bg-slate-800 px-3 py-1.5 text-xs font-medium text-slate-200 transition hover:bg-slate-700"
                >
                  Sign out
                </button>
              </>
            ) : (
              <>
                <span className="hidden rounded-full border border-slate-700 bg-slate-800 px-3 py-1 text-xs font-medium text-slate-300 sm:inline-flex">
                  M5 Live Tracking
                </span>
                <Link
                  to="/login"
                  className="rounded-lg bg-rose-600 px-3 py-1.5 text-xs font-medium text-white transition hover:bg-rose-500"
                >
                  Sign in
                </Link>
              </>
            )}
          </div>
        </div>
      </header>

      <main className="mx-auto w-full max-w-5xl flex-1 px-6 py-10">
        <Outlet />
      </main>

      <footer className="border-t border-slate-800 py-5 text-center text-xs text-slate-500">
        Tomato Live &middot; Order Dispatch and Live Tracking Backend
      </footer>
    </div>
  );
}
