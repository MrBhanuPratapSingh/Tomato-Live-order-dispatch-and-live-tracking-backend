import { useEffect } from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { configureApiAuth } from '../api/client.js';
import { AuthProvider, useAuth } from './AuthContext.jsx';

vi.mock('../api/client.js', async () => {
  let tokenGetter = () => null;
  let unauthorizedHandler = null;
  return {
    API_BASE_URL: 'http://localhost:8080',
    configureApiAuth: vi.fn(({ getToken, onUnauthorized }) => {
      tokenGetter = getToken;
      unauthorizedHandler = onUnauthorized;
    }),
    getConfiguredToken: () => tokenGetter(),
    triggerUnauthorized: (msg) => unauthorizedHandler?.(msg),
    apiClient: {
      post: vi.fn(),
      get: vi.fn(),
    },
  };
});

describe('AuthContext synchronous token initialization', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.sessionStorage.clear();
  });

  it('registers Bearer token getter before child useEffect runs on refresh with stored session', async () => {
    window.sessionStorage.setItem(
      'tomato_live_auth',
      JSON.stringify({
        accessToken: 'persisted-jwt-token',
        tokenType: 'Bearer',
        userId: 'cust-42',
        name: 'Test Customer',
        email: 'cust@example.com',
        role: 'CUSTOMER',
      })
    );

    const { getConfiguredToken } = await import('../api/client.js');
    let tokenSeenInChildEffect = null;

    function ChildProbe() {
      const { user } = useAuth();
      useEffect(() => {
        tokenSeenInChildEffect = getConfiguredToken();
      }, []);
      return <div>{user?.email || 'logged-out'}</div>;
    }

    render(
      <AuthProvider>
        <ChildProbe />
      </AuthProvider>
    );

    expect(screen.getByText('cust@example.com')).toBeInTheDocument();
    expect(tokenSeenInChildEffect).toBe('persisted-jwt-token');
    expect(configureApiAuth).toHaveBeenCalled();
  });

  it('clears token immediately when 401 unauthorized handler fires', async () => {
    window.sessionStorage.setItem(
      'tomato_live_auth',
      JSON.stringify({
        accessToken: 'expiring-jwt',
        tokenType: 'Bearer',
        userId: 'cust-1',
        name: 'User',
        email: 'u@example.com',
        role: 'CUSTOMER',
      })
    );

    const { getConfiguredToken, triggerUnauthorized } = await import('../api/client.js');

    function StatusView() {
      const { isAuthenticated, authNotice } = useAuth();
      return (
        <div>
          <span>{isAuthenticated ? 'signed-in' : 'signed-out'}</span>
          {authNotice ? <span>{authNotice}</span> : null}
        </div>
      );
    }

    render(
      <AuthProvider>
        <StatusView />
      </AuthProvider>
    );

    expect(screen.getByText('signed-in')).toBeInTheDocument();
    expect(getConfiguredToken()).toBe('expiring-jwt');

    triggerUnauthorized('Your session has expired. Please sign in again.');

    await waitFor(() => {
      expect(screen.getByText('signed-out')).toBeInTheDocument();
      expect(screen.getByText('Your session has expired. Please sign in again.')).toBeInTheDocument();
    });
    expect(getConfiguredToken()).toBeNull();
    expect(window.sessionStorage.getItem('tomato_live_auth')).toBeNull();
  });
});
