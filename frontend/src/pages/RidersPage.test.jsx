import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import RidersPage, { OFFERS_POLL_INTERVAL_MS } from './RidersPage.jsx';

const mockUseAuth = vi.fn();
const mockApiGet = vi.fn();
const mockApiPost = vi.fn();

vi.mock('../context/AuthContext.jsx', () => ({
  useAuth: () => mockUseAuth(),
}));

vi.mock('../api/client.js', () => ({
  apiClient: {
    get: (...args) => mockApiGet(...args),
    post: (...args) => mockApiPost(...args),
  },
}));

function renderRiders() {
  return render(
    <MemoryRouter>
      <RidersPage />
    </MemoryRouter>
  );
}

describe('RidersPage automatic offer polling', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'rider-1', email: 'rider@example.com', role: 'RIDER' },
    });
    mockApiGet.mockResolvedValue({
      data: {
        offers: [{ offer_id: 'offer-1', order_id: 'order-1' }],
      },
    });
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  async function flushMicrotasks() {
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
      await Promise.resolve();
    });
  }

  it('fetches immediately on mount and polls every 5 seconds', async () => {
    renderRiders();
    await flushMicrotasks();

    expect(mockApiGet).toHaveBeenCalledTimes(1);
    expect(mockApiGet).toHaveBeenCalledWith(
      '/api/riders/rider-1/offers',
      expect.objectContaining({ signal: expect.any(AbortSignal) })
    );
    expect(screen.getByText('Order: order-1')).toBeInTheDocument();
    expect(screen.getByText('Offer: offer-1')).toBeInTheDocument();

    // Advance 5s -> second poll
    await act(async () => {
      vi.advanceTimersByTime(OFFERS_POLL_INTERVAL_MS);
    });
    await flushMicrotasks();
    expect(mockApiGet).toHaveBeenCalledTimes(2);

    // Advance another 5s -> third poll
    await act(async () => {
      vi.advanceTimersByTime(OFFERS_POLL_INTERVAL_MS);
    });
    await flushMicrotasks();
    expect(mockApiGet).toHaveBeenCalledTimes(3);
  });

  it('prevents overlapping requests when an earlier poll is still in flight', async () => {
    let resolveFirst;
    mockApiGet.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveFirst = resolve;
        })
    );

    renderRiders();
    await flushMicrotasks();
    expect(mockApiGet).toHaveBeenCalledTimes(1);

    // 2 intervals fire while first request is still pending -> no overlap.
    await act(async () => {
      vi.advanceTimersByTime(OFFERS_POLL_INTERVAL_MS * 2);
    });
    await flushMicrotasks();
    expect(mockApiGet).toHaveBeenCalledTimes(1);

    // Resolve first request; next interval polls normally.
    await act(async () => {
      resolveFirst({
        data: { offers: [{ offer_id: 'offer-2', order_id: 'order-2' }] },
      });
    });
    await flushMicrotasks();
    expect(screen.getByText('Order: order-2')).toBeInTheDocument();

    await act(async () => {
      vi.advanceTimersByTime(OFFERS_POLL_INTERVAL_MS);
    });
    await flushMicrotasks();
    expect(mockApiGet).toHaveBeenCalledTimes(2);
  });

  it('cleans up polling interval and aborts pending request on unmount', async () => {
    let capturedSignal = null;
    mockApiGet.mockImplementation((_url, options) => {
      capturedSignal = options.signal;
      return new Promise(() => {});
    });

    const { unmount } = renderRiders();
    await flushMicrotasks();
    expect(capturedSignal).not.toBeNull();
    expect(capturedSignal.aborted).toBe(false);

    unmount();
    expect(capturedSignal.aborted).toBe(true);

    await act(async () => {
      vi.advanceTimersByTime(OFFERS_POLL_INTERVAL_MS * 3);
    });
    expect(mockApiGet).toHaveBeenCalledTimes(1);
  });

  it('stops polling, clears offers, aborts in-flight request, and switches cleanly on rider change or sign-out', async () => {
    let firstSignal = null;
    mockApiGet
      .mockImplementationOnce((_url, options) => {
        firstSignal = options.signal;
        return new Promise(() => {});
      })
      .mockResolvedValue({
        data: { offers: [{ offer_id: 'offer-2', order_id: 'order-2' }] },
      });

    const { rerender } = renderRiders();
    await flushMicrotasks();
    expect(mockApiGet).toHaveBeenCalledTimes(1);
    expect(firstSignal.aborted).toBe(false);

    // Switch to another rider while request #1 is in flight -> aborts it & polls new rider ID.
    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'rider-2', email: 'rider2@example.com', role: 'RIDER' },
    });
    rerender(
      <MemoryRouter>
        <RidersPage />
      </MemoryRouter>
    );
    await flushMicrotasks();
    expect(firstSignal.aborted).toBe(true);
    expect(mockApiGet).toHaveBeenLastCalledWith(
      '/api/riders/rider-2/offers',
      expect.objectContaining({ signal: expect.any(AbortSignal) })
    );
    expect(screen.getByText('Order: order-2')).toBeInTheDocument();

    // Sign out -> stops polling completely.
    const callsBeforeSignOut = mockApiGet.mock.calls.length;
    mockUseAuth.mockReturnValue({ isAuthenticated: false, user: null });
    rerender(
      <MemoryRouter>
        <RidersPage />
      </MemoryRouter>
    );
    await flushMicrotasks();
    await act(async () => {
      vi.advanceTimersByTime(OFFERS_POLL_INTERVAL_MS * 3);
    });
    expect(mockApiGet).toHaveBeenCalledTimes(callsBeforeSignOut);
  });

  it('preserves manual Refresh Offers button', async () => {
    renderRiders();
    await flushMicrotasks();
    expect(mockApiGet).toHaveBeenCalledTimes(1);

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Refresh Offers' }));
    });
    await flushMicrotasks();
    expect(mockApiGet).toHaveBeenCalledTimes(2);
  });

  it('handles network errors gracefully without crashing and recovers on next poll', async () => {
    mockApiGet
      .mockRejectedValueOnce(new Error('Network down'))
      .mockResolvedValueOnce({
        data: { offers: [{ offer_id: 'offer-9', order_id: 'order-9' }] },
      });

    renderRiders();
    await flushMicrotasks();
    expect(screen.getByRole('alert')).toHaveTextContent(/Unable to load pending offers/i);

    await act(async () => {
      vi.advanceTimersByTime(OFFERS_POLL_INTERVAL_MS);
    });
    await flushMicrotasks();

    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(screen.getByText('Order: order-9')).toBeInTheDocument();
  });

  it('displays expiry time only when provided by the API response', async () => {
    mockApiGet.mockResolvedValueOnce({
      data: {
        offers: [
          {
            offer_id: 'offer-exp',
            order_id: 'order-exp',
            expires_at: '2026-12-24T12:00:30Z',
          },
        ],
      },
    });

    renderRiders();
    await flushMicrotasks();
    expect(screen.getByText(/Expires:/i)).toBeInTheDocument();
  });

  it('removes accepted offer immediately, aborts in-flight poll, and fetches fresh offers', async () => {
    let pollSignal;
    mockApiGet
      .mockResolvedValueOnce({
        data: { offers: [{ offer_id: 'offer-1', order_id: 'order-1' }] },
      })
      .mockImplementationOnce((_url, config) => {
        pollSignal = config?.signal;
        return new Promise(() => {});
      })
      .mockResolvedValueOnce({
        data: { offers: [] },
      });
    mockApiPost.mockResolvedValueOnce({ data: { status: 'ACCEPTED' } });

    renderRiders();
    await flushMicrotasks();
    expect(screen.getByText('Order: order-1')).toBeInTheDocument();

    // Start an in-flight 5s background poll.
    await act(async () => {
      vi.advanceTimersByTime(OFFERS_POLL_INTERVAL_MS);
    });
    await flushMicrotasks();
    expect(mockApiGet).toHaveBeenCalledTimes(2);
    expect(pollSignal.aborted).toBe(false);

    // Accept offer while background poll is still pending.
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Accept' }));
    });
    await flushMicrotasks();

    expect(pollSignal.aborted).toBe(true);
    expect(screen.queryByText('Order: order-1')).not.toBeInTheDocument();
    expect(mockApiGet).toHaveBeenCalledTimes(3);
    expect(screen.getByText(/Offer accepted/i)).toBeInTheDocument();
  });

  it('resets transient rider form state and aborts pending manual ping on rider switch', async () => {
    let manualSignal;
    mockApiPost.mockImplementationOnce((_url, _body, config) => {
      manualSignal = config?.signal;
      return new Promise(() => {});
    });

    const { rerender } = renderRiders();
    await flushMicrotasks();

    fireEvent.change(screen.getByLabelText('Latitude'), { target: { value: '28.6315' } });
    fireEvent.change(screen.getByLabelText('Longitude'), { target: { value: '77.2167' } });
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Send GPS Ping' }));
    });
    expect(manualSignal.aborted).toBe(false);

    mockUseAuth.mockReturnValue({
      isAuthenticated: true,
      user: { userId: 'rider-2', email: 'rider2@example.com', role: 'RIDER' },
    });
    rerender(
      <MemoryRouter>
        <RidersPage />
      </MemoryRouter>
    );
    await flushMicrotasks();

    expect(manualSignal.aborted).toBe(true);
    expect(screen.getByLabelText('Latitude').value).toBe('');
    expect(screen.getByLabelText('Longitude').value).toBe('');
    expect(screen.queryByText(/Not confirmed yet/i)).toBeInTheDocument();
  });
});
