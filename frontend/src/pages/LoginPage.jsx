import { Link, Navigate, useLocation, useNavigate } from 'react-router-dom';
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

  // Allow only same-origin relative paths (reject protocol-relative "//" or external URLs).
  if (
    typeof candidate === 'string' &&
    candidate.startsWith('/') &&
    !candidate.startsWith('//') &&
    !candidate.startsWith('/login')
  ) {
    return candidate;
  }
  return '/';
}

export default function LoginPage() {
  const { isAuthenticated } = useAuth();
  const location = useLocation();
  const navigate = useNavigate();

  const destination = resolveSafeRedirect(location);

  if (isAuthenticated) {
    return <Navigate to={destination} replace />;
  }

  return (
    <div className="space-y-6">
      <div className="text-center">
        <Link to="/" className="text-xs font-medium text-rose-400 hover:text-rose-300">
          &larr; Back to Home
        </Link>
      </div>
      <LoginForm
        heading="Sign in to Tomato Live"
        onSuccess={() => navigate(destination, { replace: true })}
      />
    </div>
  );
}
