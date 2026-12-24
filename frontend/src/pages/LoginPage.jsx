import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom';
import { ShieldIcon, SupportIcon, TrackingIcon } from '../components/Icons.jsx';
import LoginForm from '../components/LoginForm.jsx';
import { useAuth } from '../context/AuthContext.jsx';

function resolveSafeRedirect(location) {
  const stateTarget = location.state?.from;
  const fromState =
    typeof stateTarget === 'string'
      ? stateTarget
      : typeof stateTarget?.pathname === 'string'
        ? `${stateTarget.pathname}${stateTarget.search || ''}${stateTarget.hash || ''}`
        : null;

  const params = new URLSearchParams(location.search || '');
  const fromQuery = params.get('redirect');
  const candidate = fromState || fromQuery;

  // Allow only safe same-origin relative paths (reject "//", "/\", external URLs, /login, /register).
  if (
    typeof candidate === 'string' &&
    candidate.startsWith('/') &&
    !/^\/[\\/]/.test(candidate) &&
    !/^\/(login|register)(\/|\?|#|$)/i.test(candidate)
  ) {
    return candidate;
  }
  return '/';
}

const HIGHLIGHTS = [
  {
    icon: TrackingIcon,
    title: 'Real-time SSE Tracking',
    detail: 'Live Leaflet map updates and Haversine ETA streams authenticated with Bearer JWT.',
  },
  {
    icon: ShieldIcon,
    title: 'Role-Based Operations',
    detail: 'Secure ownership enforcement for customers, restaurants, riders, and administrators.',
  },
  {
    icon: SupportIcon,
    title: 'Grounded Support Diagnostics',
    detail: 'Instant delay classifications powered by live order, payment, and dispatch state.',
  },
];

export default function LoginPage() {
  const { isAuthenticated } = useAuth();
  const location = useLocation();
  const navigate = useNavigate();

  const destination = resolveSafeRedirect(location);

  if (isAuthenticated) {
    return <Navigate to={destination} replace />;
  }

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
            Operations &amp; Delivery Platform
          </div>
          <h2 className="text-3xl font-bold tracking-tight text-slate-900">
            Monitor dispatches, track riders live, and resolve delays faster.
          </h2>
          <p className="text-sm leading-relaxed text-slate-600">
            Sign in with your Tomato Live credentials to access order lookup, live map tracking,
            rider offer dispatch controls, and grounded customer support.
          </p>

          <ul className="space-y-4 pt-2">
            {HIGHLIGHTS.map(({ icon: Icon, title, detail }) => (
              <li key={title} className="flex items-start gap-3">
                <span className="mt-0.5 inline-flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-slate-200 bg-white text-red-600 shadow-xs">
                  <Icon className="h-4.5 w-4.5" />
                </span>
                <div>
                  <div className="text-sm font-semibold text-slate-900">{title}</div>
                  <div className="text-xs leading-relaxed text-slate-500">{detail}</div>
                </div>
              </li>
            ))}
          </ul>
        </div>

        <div className="space-y-4">
          <LoginForm
            heading="Sign in to Tomato Live"
            notice={location.state?.notice || null}
            onSuccess={() => navigate(destination, { replace: true })}
          />
          <p className="text-center text-xs text-slate-600">
            New to Tomato Live?{' '}
            <Link to="/register" className="font-semibold text-red-600 hover:text-red-700">
              Create Account
            </Link>
          </p>
        </div>
      </div>
    </div>
  );
}
