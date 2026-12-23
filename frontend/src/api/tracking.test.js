import { describe, expect, it, vi } from 'vitest';
import { connectOrderTracking, createSseParser } from './tracking.js';

function createStreamResponse(chunks, { status = 200, headers = { 'content-type': 'text/event-stream;charset=UTF-8' } } = {}) {
  const encoder = new TextEncoder();
  const stream = new ReadableStream({
    start(controller) {
      for (const chunk of chunks) {
        controller.enqueue(encoder.encode(chunk));
      }
      controller.close();
    },
  });
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: new Headers(headers),
    body: stream,
    json: async () => ({}),
  };
}

function createJsonErrorResponse(status, message) {
  return {
    ok: false,
    status,
    headers: new Headers({ 'content-type': 'application/json' }),
    json: async () => ({ status, message }),
  };
}

describe('createSseParser', () => {
  it('parses frames split across arbitrary chunk boundaries and ignores keepalive comments', () => {
    const events = [];
    const parser = createSseParser((frame) => events.push(frame));

    parser.push(':keepalive\r\n\r\n');
    parser.push('id:1\r\neve');
    parser.push('nt:snapshot\r\ndata:{"orderId":"abc",');
    parser.push('"status":"PLACED"}\r\n\r\nid:2\nevent:rider-location\n');
    parser.push('data:{"latitude":28.61,\n');
    parser.push('data:"longitude":77.21}\n\n');
    parser.flush();

    expect(events).toEqual([
      { id: '1', event: 'snapshot', data: '{"orderId":"abc","status":"PLACED"}' },
      { id: '2', event: 'rider-location', data: '{"latitude":28.61,\n"longitude":77.21}' },
    ]);
  });
});

describe('connectOrderTracking', () => {
  it('sends Bearer JWT in Authorization header only (never in URL) and receives all backend event types', async () => {
    const orderId = '550e8400-e29b-41d4-a716-446655440000';
    const token = 'secret-jwt-value';
    const received = [];
    const states = [];

    const chunks = [
      'id:1\nevent:snapshot\ndata:{"orderId":"' + orderId + '","status":"PLACED","riderOnline":false}\n\n',
      'id:2\nevent:order-status\ndata:{"orderId":"' + orderId + '","status":"READY","riderOnline":false}\n\n',
      'id:3\nevent:rider-assigned\ndata:{"orderId":"' + orderId + '","status":"READY","assignedRiderId":"r1","riderOnline":true}\n\n',
      'id:4\nevent:rider-location\ndata:{"orderId":"' + orderId + '","status":"PICKED_UP","riderOnline":true,"riderLocation":{"latitude":28.62,"longitude":77.21}}\n\n',
      'id:5\nevent:rider-offline\ndata:{"orderId":"' + orderId + '","status":"PICKED_UP","riderOnline":false,"riderLocation":null}\n\n',
      'id:6\nevent:order-status\ndata:{"orderId":"' + orderId + '","status":"DELIVERED","riderOnline":false}\n\n',
    ];

    const fetchImpl = vi.fn(async () => createStreamResponse(chunks));

    const connection = connectOrderTracking({
      orderId,
      token,
      baseUrl: 'http://localhost:8080',
      fetchImpl,
      onEvent: (evt) => received.push(evt),
      onStateChange: (s) => states.push(s),
    });

    await vi.waitFor(() => {
      expect(states).toContain('completed');
    });

    expect(fetchImpl).toHaveBeenCalledTimes(1);
    const [url, options] = fetchImpl.mock.calls[0];
    expect(url).toBe(`http://localhost:8080/api/orders/${orderId}/track`);
    expect(url).not.toContain(token);
    expect(url).not.toContain('token=');
    expect(options.headers.Authorization).toBe(`Bearer ${token}`);
    expect(options.headers.Accept).toBe('text/event-stream');

    expect(received.map((e) => e.event)).toEqual([
      'snapshot',
      'order-status',
      'rider-assigned',
      'rider-location',
      'rider-offline',
      'order-status',
    ]);
    expect(states).toEqual(['connecting', 'live', 'completed']);

    connection.abort();
  });

  it('stops reconnecting and calls onUnauthorized on 401', async () => {
    const fetchImpl = vi.fn(async () => createJsonErrorResponse(401, 'Unauthorized'));
    const onUnauthorized = vi.fn();
    const onError = vi.fn();
    const states = [];

    connectOrderTracking({
      orderId: 'order-1',
      token: 'expired-token',
      fetchImpl,
      onUnauthorized,
      onError,
      onStateChange: (s) => states.push(s),
    });

    await vi.waitFor(() => {
      expect(onUnauthorized).toHaveBeenCalledTimes(1);
    });

    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(onError).toHaveBeenCalledWith(expect.objectContaining({ status: 401 }));
    expect(states[states.length - 1]).toBe('error');
  });

  it('stops reconnecting on 403 and 404', async () => {
    for (const status of [403, 404]) {
      const fetchImpl = vi.fn(async () => createJsonErrorResponse(status, 'Denied or missing'));
      const onError = vi.fn();

      connectOrderTracking({
        orderId: 'order-1',
        token: 'valid-token',
        fetchImpl,
        onError,
      });

      await vi.waitFor(() => {
        expect(onError).toHaveBeenCalledWith(expect.objectContaining({ status }));
      });
      expect(fetchImpl).toHaveBeenCalledTimes(1);
    }
  });

  it('reconnects with exponential backoff on transient failures and stops on abort()', async () => {
    vi.useFakeTimers();
    try {
      const states = [];
      let aborted = false;
      const fetchImpl = vi.fn(async (_url, options) => {
        options.signal.addEventListener('abort', () => {
          aborted = true;
        });
        throw new Error('Network error');
      });

      const connection = connectOrderTracking({
        orderId: 'order-1',
        token: 'valid-token',
        fetchImpl,
        initialBackoffMs: 100,
        maxBackoffMs: 1000,
        jitterFn: () => 0,
        onStateChange: (s) => states.push(s),
      });

      await Promise.resolve();
      await Promise.resolve();
      expect(fetchImpl).toHaveBeenCalledTimes(1);
      expect(states).toContain('reconnecting');

      await vi.advanceTimersByTimeAsync(99);
      expect(fetchImpl).toHaveBeenCalledTimes(1);

      await vi.advanceTimersByTimeAsync(1);
      expect(fetchImpl).toHaveBeenCalledTimes(2);

      await vi.advanceTimersByTimeAsync(199);
      expect(fetchImpl).toHaveBeenCalledTimes(2);

      await vi.advanceTimersByTimeAsync(1);
      expect(fetchImpl).toHaveBeenCalledTimes(3);

      connection.abort();
      await vi.advanceTimersByTimeAsync(5000);
      expect(fetchImpl).toHaveBeenCalledTimes(3);
      expect(aborted).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });

  it('does not reconnect after CANCELLED terminal status', async () => {
    vi.useFakeTimers();
    try {
      const fetchImpl = vi.fn(async () =>
        createStreamResponse([
          'id:1\nevent:snapshot\ndata:{"orderId":"order-1","status":"CANCELLED","riderOnline":false}\n\n',
        ])
      );
      const states = [];

      connectOrderTracking({
        orderId: 'order-1',
        token: 'valid-token',
        fetchImpl,
        onStateChange: (s) => states.push(s),
      });

      await vi.advanceTimersByTimeAsync(5000);
      expect(fetchImpl).toHaveBeenCalledTimes(1);
      expect(states).toContain('completed');
    } finally {
      vi.useRealTimers();
    }
  });
});
