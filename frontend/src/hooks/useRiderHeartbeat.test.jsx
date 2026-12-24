import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { HEARTBEAT_INTERVAL_MS, RIDER_ONLINE_TTL_MS, useRiderHeartbeat } from './useRiderHeartbeat.js';

const mockApiPost = vi.fn();

vi.mock('../api/client.js', () => ({
  apiClient: {
    post: (...args) => mockApiPost(...args),
  },
}));

function setGeolocationMock(impl) {
  Object.defineProperty(globalThis.navigator, 'geolocation', {
    configurable: true,
    value: impl,
  });
}

describe('useRiderHeartbeat', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-24T10:00:00Z'));
    vi.clearAllMocks();
    setGeolocationMock({
      getCurrentPosition: vi.fn((success) => {
        success({
          coords: { latitude: 28.6315, longitude: 77.2167 },
        });
      }),
    });
    mockApiPost.mockImplementation((url, body) =>
      Promise.resolve({
        data: {
          riderId: 'rider-1',
          latitude: body.latitude,
          longitude: body.longitude,
          lastUpdatedAt: new Date().toISOString(),
          online: true,
        },
      })
    );
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  async function flushAsync() {
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
      await Promise.resolve();
    });
  }

  it('starts heartbeat immediately and sends location updates every 5 seconds', async () => {
    const { result } = renderHook(() =>
      useRiderHeartbeat({
        riderId: 'rider-1',
        enabled: true,
        mode: 'geolocation',
      })
    );

    expect(result.current.sharingState).toBe('stopped');
    expect(result.current.isConfirmedOnline).toBe(false);

    act(() => {
      result.current.start();
    });
    await flushAsync();

    expect(mockApiPost).toHaveBeenCalledTimes(1);
    expect(mockApiPost).toHaveBeenCalledWith(
      '/api/riders/rider-1/location',
      { latitude: 28.6315, longitude: 77.2167 },
      expect.objectContaining({ signal: expect.any(AbortSignal) })
    );
    expect(result.current.sharingState).toBe('sharing');
    expect(result.current.isConfirmedOnline).toBe(true);
    expect(result.current.lastSuccessAt).toBeTruthy();

    await act(async () => {
      vi.advanceTimersByTime(HEARTBEAT_INTERVAL_MS);
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(2);

    await act(async () => {
      vi.advanceTimersByTime(HEARTBEAT_INTERVAL_MS);
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(3);
  });

  it('stops heartbeat and sends no further updates after stop()', async () => {
    const { result } = renderHook(() =>
      useRiderHeartbeat({
        riderId: 'rider-1',
        enabled: true,
        mode: 'geolocation',
      })
    );

    act(() => {
      result.current.start();
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(1);

    act(() => {
      result.current.stop();
    });
    expect(result.current.sharingState).toBe('stopped');
    expect(result.current.isActive).toBe(false);

    await act(async () => {
      vi.advanceTimersByTime(HEARTBEAT_INTERVAL_MS * 4);
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(1);
  });

  it('expires confirmed online indicator after 60 seconds without a successful ping', async () => {
    const { result } = renderHook(() =>
      useRiderHeartbeat({
        riderId: 'rider-1',
        enabled: true,
        mode: 'geolocation',
      })
    );

    act(() => {
      result.current.start();
    });
    await flushAsync();
    expect(result.current.isConfirmedOnline).toBe(true);

    act(() => {
      result.current.stop();
    });

    await act(async () => {
      vi.advanceTimersByTime(RIDER_ONLINE_TTL_MS + HEARTBEAT_INTERVAL_MS);
    });
    expect(result.current.isConfirmedOnline).toBe(false);
  });

  it('stops heartbeat and clears confirmed state on sign-out or rider change', async () => {
    const { result, rerender } = renderHook(
      ({ riderId, enabled }) =>
        useRiderHeartbeat({
          riderId,
          enabled,
          mode: 'geolocation',
        }),
      { initialProps: { riderId: 'rider-1', enabled: true } }
    );

    act(() => {
      result.current.start();
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(1);

    // Sign out
    rerender({ riderId: null, enabled: false });
    expect(result.current.sharingState).toBe('stopped');
    expect(result.current.lastSuccessAt).toBeNull();
    expect(result.current.isConfirmedOnline).toBe(false);

    await act(async () => {
      vi.advanceTimersByTime(HEARTBEAT_INTERVAL_MS * 3);
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(1);

    // Re-authenticate as a different rider
    rerender({ riderId: 'rider-2', enabled: true });
    expect(result.current.isActive).toBe(false);
    expect(result.current.lastSuccessAt).toBeNull();
  });

  it('cleans up interval and aborts in-flight request on unmount', async () => {
    let capturedSignal = null;
    mockApiPost.mockImplementation((_url, _body, options) => {
      capturedSignal = options.signal;
      return new Promise(() => {});
    });

    const { result, unmount } = renderHook(() =>
      useRiderHeartbeat({
        riderId: 'rider-1',
        enabled: true,
        mode: 'geolocation',
      })
    );

    act(() => {
      result.current.start();
    });
    await flushAsync();
    expect(capturedSignal).not.toBeNull();
    expect(capturedSignal.aborted).toBe(false);

    unmount();
    expect(capturedSignal.aborted).toBe(true);

    await act(async () => {
      vi.advanceTimersByTime(HEARTBEAT_INTERVAL_MS * 3);
    });
    expect(mockApiPost).toHaveBeenCalledTimes(1);
  });

  it('handles network failures cleanly without showing Online confirmation', async () => {
    mockApiPost.mockRejectedValueOnce(new Error('Network down'));

    const { result } = renderHook(() =>
      useRiderHeartbeat({
        riderId: 'rider-1',
        enabled: true,
        mode: 'geolocation',
      })
    );

    act(() => {
      result.current.start();
    });
    await flushAsync();

    expect(result.current.sharingState).toBe('failed');
    expect(result.current.isConfirmedOnline).toBe(false);
    expect(result.current.lastSuccessAt).toBeNull();
    expect(result.current.error).toMatch(/Location update failed/i);

    // Subsequent tick recovers automatically when network returns.
    await act(async () => {
      vi.advanceTimersByTime(HEARTBEAT_INTERVAL_MS);
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(2);
    expect(result.current.sharingState).toBe('sharing');
    expect(result.current.isConfirmedOnline).toBe(true);
  });

  it('stops gracefully when browser geolocation permission is denied', async () => {
    setGeolocationMock({
      getCurrentPosition: vi.fn((_success, onError) => {
        onError({ code: 1, message: 'User denied Geolocation' });
      }),
    });

    const { result } = renderHook(() =>
      useRiderHeartbeat({
        riderId: 'rider-1',
        enabled: true,
        mode: 'geolocation',
      })
    );

    act(() => {
      result.current.start();
    });
    await flushAsync();

    expect(mockApiPost).not.toHaveBeenCalled();
    expect(result.current.sharingState).toBe('failed');
    expect(result.current.isActive).toBe(false);
    expect(result.current.isConfirmedOnline).toBe(false);
    expect(result.current.error).toMatch(/permission denied/i);

    await act(async () => {
      vi.advanceTimersByTime(HEARTBEAT_INTERVAL_MS * 3);
    });
    await flushAsync();
    expect(mockApiPost).not.toHaveBeenCalled();
  });

  it('prevents overlapping requests when a previous ping is still in flight', async () => {
    let resolveFirst;
    mockApiPost.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveFirst = resolve;
        })
    );

    const { result } = renderHook(() =>
      useRiderHeartbeat({
        riderId: 'rider-1',
        enabled: true,
        mode: 'geolocation',
      })
    );

    act(() => {
      result.current.start();
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(1);
    expect(result.current.sharingState).toBe('updating');
    expect(result.current.isConfirmedOnline).toBe(false);

    // Fire 3 interval ticks while request #1 is still hanging.
    await act(async () => {
      vi.advanceTimersByTime(HEARTBEAT_INTERVAL_MS * 3);
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(1);

    await act(async () => {
      resolveFirst({
        data: {
          riderId: 'rider-1',
          latitude: 28.6315,
          longitude: 77.2167,
          lastUpdatedAt: new Date().toISOString(),
          online: true,
        },
      });
    });
    await flushAsync();
    expect(result.current.sharingState).toBe('sharing');
    expect(result.current.isConfirmedOnline).toBe(true);

    // Next tick proceeds normally once in-flight completes.
    await act(async () => {
      vi.advanceTimersByTime(HEARTBEAT_INTERVAL_MS);
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(2);
  });

  it('does not create duplicate intervals on repeated start() calls', async () => {
    const { result } = renderHook(() =>
      useRiderHeartbeat({
        riderId: 'rider-1',
        enabled: true,
        mode: 'geolocation',
      })
    );

    act(() => {
      result.current.start();
      result.current.start();
      result.current.start();
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(1);

    await act(async () => {
      vi.advanceTimersByTime(HEARTBEAT_INTERVAL_MS);
    });
    await flushAsync();
    expect(mockApiPost).toHaveBeenCalledTimes(2);
  });

  it('uses local receipt time for 60s TTL countdown regardless of server clock skew', async () => {
    const skewedServerTimestamp = '2020-01-01T00:00:00.000Z';
    mockApiPost.mockResolvedValueOnce({
      data: {
        latitude: 28.6315,
        longitude: 77.2167,
        lastUpdatedAt: skewedServerTimestamp,
      },
    });

    const { result } = renderHook(() =>
      useRiderHeartbeat({
        riderId: 'rider-1',
        enabled: true,
        mode: 'geolocation',
      })
    );

    act(() => {
      result.current.start();
    });
    await flushAsync();

    // Still online immediately despite a 6-year skewed server timestamp.
    expect(result.current.isConfirmedOnline).toBe(true);
    // Server timestamp is preserved for display.
    expect(result.current.lastSuccessAt).toBe(skewedServerTimestamp);

    // Stop further ticks so TTL expires naturally after 60s local time.
    act(() => {
      result.current.stop();
    });
    await act(async () => {
      vi.advanceTimersByTime(65000);
    });
    expect(result.current.isConfirmedOnline).toBe(false);
  });
});
