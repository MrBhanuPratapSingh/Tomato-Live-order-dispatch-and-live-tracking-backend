import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { useOrderTracking } from './useOrderTracking.js';

function createControlledStream() {
  const encoder = new TextEncoder();
  let controller;
  const stream = new ReadableStream({
    start(c) {
      controller = c;
    },
  });
  return {
    response: {
      ok: true,
      status: 200,
      headers: new Headers({ 'content-type': 'text/event-stream;charset=UTF-8' }),
      body: stream,
    },
    push(text) {
      controller.enqueue(encoder.encode(text));
    },
    close() {
      controller.close();
    },
  };
}

describe('useOrderTracking', () => {
  it('transitions connecting -> live -> completed and ignores older GPS timestamps', async () => {
    const sse = createControlledStream();
    const fetchImpl = vi.fn(async () => sse.response);

    const { result, unmount } = renderHook(() =>
      useOrderTracking('order-123', 'jwt-token', { fetchImpl })
    );

    expect(result.current.connectionState).toBe('connecting');

    await waitFor(() => {
      expect(result.current.connectionState).toBe('live');
    });

    act(() => {
      sse.push(
        'id:1\nevent:snapshot\ndata:{"orderId":"order-123","status":"PICKED_UP","assignedRiderId":"r1","riderOnline":true,"riderLocation":{"latitude":28.62,"longitude":77.21,"lastUpdatedAt":"2026-12-23T18:30:10Z"},"eta":{"etaMinutes":6,"distanceKm":2.1,"etaPhase":"TO_DESTINATION"}}\n\n'
      );
    });

    await waitFor(() => {
      expect(result.current.snapshot?.eta?.etaMinutes).toBe(6);
    });

    // Older GPS timestamp -> must be ignored
    act(() => {
      sse.push(
        'id:2\nevent:rider-location\ndata:{"orderId":"order-123","status":"PICKED_UP","assignedRiderId":"r1","riderOnline":true,"riderLocation":{"latitude":28.50,"longitude":77.00,"lastUpdatedAt":"2026-12-23T18:30:05Z"},"eta":{"etaMinutes":20,"distanceKm":8.0,"etaPhase":"TO_DESTINATION"}}\n\n'
      );
    });

    await new Promise((r) => setTimeout(r, 20));
    expect(result.current.snapshot.riderLocation.latitude).toBe(28.62);
    expect(result.current.snapshot.eta.etaMinutes).toBe(6);

    // Newer GPS timestamp -> accepted
    act(() => {
      sse.push(
        'id:3\nevent:rider-location\ndata:{"orderId":"order-123","status":"PICKED_UP","assignedRiderId":"r1","riderOnline":true,"riderLocation":{"latitude":28.625,"longitude":77.21,"lastUpdatedAt":"2026-12-23T18:30:15Z"},"eta":{"etaMinutes":4,"distanceKm":1.2,"etaPhase":"TO_DESTINATION"}}\n\n'
      );
    });

    await waitFor(() => {
      expect(result.current.snapshot.riderLocation.latitude).toBe(28.625);
      expect(result.current.snapshot.eta.etaMinutes).toBe(4);
    });

    // Delivered -> completed
    act(() => {
      sse.push(
        'id:4\nevent:order-status\ndata:{"orderId":"order-123","status":"DELIVERED","assignedRiderId":"r1","riderOnline":false,"riderLocation":null,"eta":{"etaMinutes":0,"distanceKm":0,"etaPhase":"COMPLETED"}}\n\n'
      );
    });

    await waitFor(() => {
      expect(result.current.connectionState).toBe('completed');
      expect(result.current.snapshot.status).toBe('DELIVERED');
    });

    unmount();
  });

  it('aborts active stream cleanly when orderId changes or component unmounts', async () => {
    const signals = [];
    const fetchImpl = vi.fn(async (_url, options) => {
      signals.push(options.signal);
      return createControlledStream().response;
    });

    const { rerender, unmount } = renderHook(
      ({ orderId }) => useOrderTracking(orderId, 'jwt-token', { fetchImpl }),
      { initialProps: { orderId: 'order-1' } }
    );

    await waitFor(() => expect(signals).toHaveLength(1));
    expect(signals[0].aborted).toBe(false);

    rerender({ orderId: 'order-2' });
    await waitFor(() => expect(signals).toHaveLength(2));
    expect(signals[0].aborted).toBe(true);
    expect(signals[1].aborted).toBe(false);

    unmount();
    expect(signals[1].aborted).toBe(true);
  });
});
