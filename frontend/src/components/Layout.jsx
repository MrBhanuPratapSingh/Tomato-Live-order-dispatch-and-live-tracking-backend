import { useEffect, useMemo, useState } from 'react';
import { Link, NavLink, Outlet, useLocation } from 'react-router-dom';
import { API_BASE_URL, apiClient } from '../api/client.js';
import { useAuth } from '../context/AuthContext.jsx';
import {
  BrandMark,
  CloseIcon,
  DashboardIcon,
  ExternalLinkIcon,
  MenuIcon,
  OrdersIcon,
  RidersIcon,
  SupportIcon,
  TrackingIcon,
} from './Icons.jsx';
import { RoleBadge } from './StatusBadge.jsx';

const NAV_ITEMS = [
  { to: '/', label: 'Dashboard', icon: DashboardIcon, end: true, roles: null },
  { to: '/orders', label: 'Orders', icon: OrdersIcon, roles: null },
  { to: '/tracking', label: 'Live Tracking', icon: TrackingIcon, roles: null },
  { to: '/riders', label: 'Riders', icon: RidersIcon, roles: ['RIDER', 'ADMIN'] },
  { to: '/support', label: 'Support', icon: SupportIcon, roles: ['CUSTOMER', 'ADMIN'] },
];

function resolvePageTitle(pathname) {
  if (pathname === '/') return 'Dashboard';
  if (pathname === '/orders') return 'Orders';
  if (pathname === '/tracking') return 'Live Tracking';
  if (pathname.startsWith('/orders/') && pathname.endsWith('/track')) return 'Live Order Tracking';
  if (pathname === '/riders') return 'Riders';
  if (pathname === '/support') return 'Support';
  if (pathname === '/login') return 'Sign in';
  if (pathname === '/register') return 'Create Account';
  return 'Tomato Live';
}

export default function Layout() {
  const { isAuthenticated, user, logout } = useAuth();
  const location = useLocation();
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [systemStatus, setSystemStatus] = useState('checking');

  useEffect(() => {
    setSidebarOpen(false);
  }, [location.pathname]);

  useEffect(() => {
    let active = true;
    const checkStatus = async () => {
      try {
        const res = await apiClient.get('/api/health');
        if (!active) {
          return;
        }
        setSystemStatus(res?.data?.status === 'UP' ? 'up' : 'down');
      } catch {
        if (active) {
          setSystemStatus('down');
        }
      }
    };
    checkStatus();
    return () => {
      active = false;
    };
  }, []);

  const visibleNavItems = useMemo(() => {
    if (!isAuthenticated || !user?.role) {
      return NAV_ITEMS;
    }
    return NAV_ITEMS.filter((item) => !item.roles || item.roles.includes(user.role));
  }, [isAuthenticated, user?.role]);

  useEffect(() => {
    if (!sidebarOpen) {
      return undefined;
    }
    const onKeyDown = (e) => {
      if (e.key === 'Escape') {
        setSidebarOpen(false);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [sidebarOpen]);

  const pageTitle = resolvePageTitle(location.pathname);

  const renderStatusPill = () => (
    <div
      className="flex items-center justify-between rounded-lg border border-slate-200 bg-slate-50 px-3 py-2 text-xs"
      data-testid="sidebar-system-status"
    >
      <span className="font-medium text-slate-600">API Status</span>
      <span className="inline-flex items-center gap-1.5 font-semibold">
        <span
          className={`h-2 w-2 rounded-full ${
            systemStatus === 'up'
              ? 'bg-emerald-500'
              : systemStatus === 'down'
                ? 'bg-amber-500'
                : 'bg-slate-300 animate-pulse'
          }`}
        />
        <span
          className={
            systemStatus === 'up'
              ? 'text-emerald-700'
              : systemStatus === 'down'
                ? 'text-amber-700'
                : 'text-slate-500'
          }
        >
          {systemStatus === 'up' ? 'Online' : systemStatus === 'down' ? 'Offline' : 'Checking'}
        </span>
      </span>
    </div>
  );

  const renderNavLinks = (onNavigate) => (
    <nav className="space-y-1 px-3 py-4" aria-label="Main navigation">
      {visibleNavItems.map(({ to, label, icon: Icon, end }) => (
        <NavLink
          key={to}
          to={to}
          end={end}
          onClick={onNavigate}
          className={({ isActive }) => {
            const trackingActive =
              to === '/tracking' && location.pathname.startsWith('/orders/') && location.pathname.endsWith('/track');
            const active = isActive || trackingActive;
            return `group flex items-center gap-3 rounded-xl px-3.5 py-2.5 text-sm font-medium transition-colors ${
              active
                ? 'bg-red-50 text-red-700'
                : 'text-slate-600 hover:bg-slate-100 hover:text-slate-900'
            }`;
          }}
        >
          {({ isActive }) => {
            const trackingActive =
              to === '/tracking' && location.pathname.startsWith('/orders/') && location.pathname.endsWith('/track');
            const active = isActive || trackingActive;
            return (
              <>
                <Icon
                  className={`h-5 w-5 shrink-0 transition-colors ${
                    active ? 'text-red-600' : 'text-slate-400 group-hover:text-slate-600'
                  }`}
                />
                <span>{label}</span>
              </>
            );
          }}
        </NavLink>
      ))}
    </nav>
  );

  return (
    <div className="min-h-screen bg-slate-50 text-slate-900">
      {/* Desktop Sidebar */}
      <aside className="fixed inset-y-0 left-0 z-30 hidden w-64 flex-col border-r border-slate-200 bg-white lg:flex">
        <div className="flex h-16 items-center gap-3 border-b border-slate-200 px-5">
          <Link to="/" className="flex items-center gap-2.5">
            <BrandMark className="h-8 w-8" />
            <div className="leading-tight">
              <div className="text-sm font-bold tracking-tight text-slate-900">Tomato Live</div>
              <div className="text-[11px] font-medium text-slate-500">Dispatch &amp; Tracking</div>
            </div>
          </Link>
        </div>

        <div className="flex-1 overflow-y-auto">{renderNavLinks()}</div>

        <div className="border-t border-slate-200 p-4 space-y-2">
          {renderStatusPill()}
          <a
            href={`${API_BASE_URL}/docs`}
            target="_blank"
            rel="noreferrer"
            className="flex items-center justify-between rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs font-medium text-slate-600 transition hover:border-slate-300 hover:bg-slate-50 hover:text-slate-900"
          >
            <span>OpenAPI Docs</span>
            <ExternalLinkIcon className="h-3.5 w-3.5 text-slate-400" />
          </a>
          <p className="px-1 text-[11px] text-slate-400">Tomato Live Operations Console</p>
        </div>
      </aside>

      {/* Mobile Sidebar Overlay */}
      {sidebarOpen ? (
        <div className="fixed inset-0 z-40 lg:hidden" role="dialog" aria-modal="true" aria-label="Navigation menu">
          <div
            className="fixed inset-0 bg-slate-900/40 backdrop-blur-[1px]"
            onClick={() => setSidebarOpen(false)}
          />
          <aside className="fixed inset-y-0 left-0 flex w-72 max-w-[85vw] flex-col border-r border-slate-200 bg-white shadow-xl">
            <div className="flex h-16 items-center justify-between border-b border-slate-200 px-5">
              <Link to="/" onClick={() => setSidebarOpen(false)} className="flex items-center gap-2.5">
                <BrandMark className="h-8 w-8" />
                <div className="leading-tight">
                  <div className="text-sm font-bold tracking-tight text-slate-900">Tomato Live</div>
                  <div className="text-[11px] font-medium text-slate-500">Dispatch &amp; Tracking</div>
                </div>
              </Link>
              <button
                type="button"
                onClick={() => setSidebarOpen(false)}
                aria-label="Close navigation"
                className="rounded-lg p-1.5 text-slate-500 transition hover:bg-slate-100 hover:text-slate-900"
              >
                <CloseIcon className="h-5 w-5" />
              </button>
            </div>

            <div className="flex-1 overflow-y-auto">{renderNavLinks(() => setSidebarOpen(false))}</div>

            <div className="border-t border-slate-200 p-4 space-y-2">
              {renderStatusPill()}
              <a
                href={`${API_BASE_URL}/docs`}
                target="_blank"
                rel="noreferrer"
                className="flex items-center justify-between rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs font-medium text-slate-600 transition hover:bg-slate-50 hover:text-slate-900"
              >
                <span>OpenAPI Docs</span>
                <ExternalLinkIcon className="h-3.5 w-3.5 text-slate-400" />
              </a>
            </div>
          </aside>
        </div>
      ) : null}

      {/* Main Content Area */}
      <div className="flex min-h-screen flex-col lg:pl-64">
        <header className="sticky top-0 z-20 flex h-16 items-center justify-between gap-4 border-b border-slate-200 bg-white/95 px-4 backdrop-blur sm:px-6 lg:px-8">
          <div className="flex items-center gap-3 min-w-0">
            <button
              type="button"
              onClick={() => setSidebarOpen(true)}
              aria-label="Open navigation"
              className="inline-flex rounded-lg border border-slate-200 p-2 text-slate-600 transition hover:bg-slate-100 hover:text-slate-900 lg:hidden"
            >
              <MenuIcon className="h-5 w-5" />
            </button>
            <div className="flex items-center gap-2 lg:hidden">
              <BrandMark className="h-7 w-7" />
            </div>
            <span className="truncate text-sm font-semibold text-slate-900 sm:text-base">
              {pageTitle}
            </span>
          </div>

          <div className="flex items-center gap-3">
            {isAuthenticated && user ? (
              <>
                <div className="hidden items-center gap-2 rounded-full border border-slate-200 bg-slate-50 px-3 py-1.5 sm:flex">
                  <span className="max-w-[180px] truncate text-xs font-medium text-slate-700">
                    {user.email}
                  </span>
                  <RoleBadge role={user.role} />
                </div>
                <button
                  type="button"
                  onClick={() => logout()}
                  className="rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs font-semibold text-slate-700 shadow-xs transition hover:border-slate-300 hover:bg-slate-50 hover:text-slate-900"
                >
                  Sign out
                </button>
              </>
            ) : (
              <Link
                to="/login"
                className="rounded-lg bg-red-600 px-3.5 py-1.5 text-xs font-semibold text-white shadow-xs transition hover:bg-red-700"
              >
                Sign in
              </Link>
            )}
          </div>
        </header>

        <main className="mx-auto w-full max-w-7xl flex-1 px-4 py-6 sm:px-6 lg:px-8 lg:py-8">
          <Outlet />
        </main>

        <footer className="border-t border-slate-200 bg-white px-4 py-4 text-center text-xs text-slate-500 sm:px-6 lg:px-8">
          Tomato Live &middot; Food Delivery Logistics &amp; Live Tracking Platform
        </footer>
      </div>
    </div>
  );
}
