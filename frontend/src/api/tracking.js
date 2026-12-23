import { API_BASE_URL } from './client.js';

export const TRACKING_EVENT_NAMES = Object.freeze([
  'snapshot',
  'order-status',
  'rider-assigned',
  'rider-location',
  'rider-offline',
]);

export const TERMINAL_ORDER_STATUSES = new Set(['DELIVERED', 'CANCELLED']);

const KNOWN_EVENTS = new Set(TRACKING_EVENT_NAMES);
const DEFAULT_MAX_RETRIES = 6;
const DEFAULT_INITIAL_BACKOFF_MS = 1000;
const DEFAULT_MAX_BACKOFF_MS = 15000;

/**
 * Incremental Server-Sent Events parser safe across arbitrary stream chunk boundaries.
 * Supports `id`, `event`, multi-line `data`, and ignores comment/keepalive lines (`:`).
 */
export function createSseParser(onEvent) {
  let buffer = '';
  let eventName = 'message';
  let eventId = null;
  let dataLines = [];

  const dispatch = () => {
    if (dataLines.length === 0) {
      eventName = 'message';
      eventId = null;
      return;
    }
    const rawData = dataLines.join('\n');
    const frame = {
      id: eventId,
      event: eventName,
      data: rawData,
    };
    eventName = 'message';
    eventId = null;
    dataLines = [];
    onEvent(frame);
  };

  const processLine = (line) => {
    if (line === '') {
      dispatch();
      return;
    }
    if (line.startsWith(':')) {
      // Comment / heartbeat frame (e.g. `:keepalive`).
      return;
    }
    const colonIndex = line.indexOf(':');
    let field;
    let value;
    if (colonIndex === -1) {
      field = line;
      value = '';
    } else {
      field = line.slice(0, colonIndex);
      value = line.slice(colonIndex + 1);
      if (value.startsWith(' ')) {
        value = value.slice(1);
      }
    }

    if (field === 'event') {
      eventName = value;
    } else if (field === 'id') {
      eventId = value;
    } else if (field === 'data') {
      dataLines.push(value);
    }
  };

  return {
    push(chunk) {
      buffer += chunk;
      let newlineIndex = buffer.indexOf('\n');
      while (newlineIndex !== -1) {
        let line = buffer.slice(0, newlineIndex);
        if (line.endsWith('\r')) {
          line = line.slice(0, -1);
        }
        processLine(line);
        buffer = buffer.slice(newlineIndex + 1);
        newlineIndex = buffer.indexOf('\n');
      }
    },
    flush() {
      if (buffer.length > 0) {
        let line = buffer;
        if (line.endsWith('\r')) {
          line = line.slice(0, -1);
        }
        processLine(line);
        buffer = '';
      }
      dispatch();
    },
  };
}

function buildErrorMessage(status, fallback) {
  if (status === 400) {
    return 'Invalid order ID format.';
  }
  if (status === 401) {
    return 'Authentication required. Please sign in again.';
  }
  if (status === 403) {
    return 'You do not have permission to track this order.';
  }
  if (status === 404) {
    return 'Order not found.';
  }
  return fallback || 'Unable to connect to live order tracking.';
}

async function readErrorPayload(response) {
  try {
    const contentType = response.headers?.get?.('content-type') || '';
    if (contentType.includes('application/json')) {
      const json = await response.json();
      if (json && typeof json.message === 'string' && json.message.trim()) {
        return json.message;
      }
    }
  } catch {
    // Fall back to default message without failing error handling.
  }
  return null;
}

/**
 * Opens an authenticated SSE tracking stream using `fetch()` and `ReadableStream`.
 * Never uses browser EventSource or puts JWT tokens in URL query parameters.
 */
export function connectOrderTracking({
  orderId,
  token,
  onEvent,
  onStateChange,
  onError,
  onUnauthorized,
  baseUrl = API_BASE_URL,
  fetchImpl = globalThis.fetch,
  maxRetries = DEFAULT_MAX_RETRIES,
  initialBackoffMs = DEFAULT_INITIAL_BACKOFF_MS,
  maxBackoffMs = DEFAULT_MAX_BACKOFF_MS,
  jitterFn = Math.random,
}) {
  const controller = new AbortController();
  let stopped = false;
  let terminalReached = false;
  let retryAttempt = 0;
  let retryTimer = null;

  const stopAll = () => {
    stopped = true;
    if (retryTimer !== null) {
      clearTimeout(retryTimer);
      retryTimer = null;
    }
    controller.abort();
  };

  const scheduleReconnect = () => {
    if (stopped || terminalReached) {
      return;
    }
    if (retryAttempt >= maxRetries) {
      onStateChange?.('offline');
      onError?.({
        status: null,
        message: 'Live tracking connection lost. Please retry.',
      });
      return;
    }

    const baseDelay = Math.min(maxBackoffMs, initialBackoffMs * 2 ** retryAttempt);
    const jitter = Math.floor(jitterFn() * Math.min(500, baseDelay * 0.25));
    const delay = baseDelay + jitter;
    retryAttempt += 1;

    onStateChange?.('reconnecting');
    retryTimer = setTimeout(() => {
      retryTimer = null;
      if (!stopped && !terminalReached) {
        void openStream(true);
      }
    }, delay);
  };

  const openStream = async (isReconnect) => {
    if (stopped || terminalReached) {
      return;
    }
    onStateChange?.(isReconnect ? 'reconnecting' : 'connecting');

    const url = `${baseUrl}/api/orders/${encodeURIComponent(orderId)}/track`;

    let response;
    try {
      response = await fetchImpl(url, {
        method: 'GET',
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: 'text/event-stream',
        },
        signal: controller.signal,
      });
    } catch (err) {
      if (stopped || err?.name === 'AbortError') {
        return;
      }
      scheduleReconnect();
      return;
    }

    if (stopped) {
      return;
    }

    if (!response.ok) {
      const serverMessage = await readErrorPayload(response);
      const message = buildErrorMessage(response.status, serverMessage);

      if (response.status === 401) {
        onStateChange?.('error');
        onError?.({ status: 401, message });
        onUnauthorized?.(message);
        stopAll();
        return;
      }

      if (response.status === 400 || response.status === 403 || response.status === 404) {
        onStateChange?.('error');
        onError?.({ status: response.status, message });
        stopAll();
        return;
      }

      scheduleReconnect();
      return;
    }

    if (!response.body || typeof response.body.getReader !== 'function') {
      scheduleReconnect();
      return;
    }

    retryAttempt = 0;
    onStateChange?.('live');

    const reader = response.body.getReader();
    const decoder = new TextDecoder('utf-8');

    const parser = createSseParser((frame) => {
      if (!KNOWN_EVENTS.has(frame.event)) {
        return;
      }
      let payload;
      try {
        payload = JSON.parse(frame.data);
      } catch {
        return;
      }
      onEvent?.({
        id: frame.id,
        event: frame.event,
        data: payload,
      });
      if (payload && TERMINAL_ORDER_STATUSES.has(payload.status)) {
        terminalReached = true;
        onStateChange?.('completed');
        stopAll();
      }
    });

    try {
      while (!stopped && !terminalReached) {
        const { value, done } = await reader.read();
        if (done) {
          break;
        }
        if (value) {
          parser.push(decoder.decode(value, { stream: true }));
        }
      }
      const tail = decoder.decode();
      if (tail) {
        parser.push(tail);
      }
      parser.flush();
    } catch (err) {
      if (stopped || terminalReached || err?.name === 'AbortError') {
        return;
      }
      scheduleReconnect();
      return;
    } finally {
      try {
        await reader.cancel();
      } catch {
        // Ignore cancel errors on closed streams.
      }
    }

    if (!stopped && !terminalReached) {
      scheduleReconnect();
    }
  };

  if (!orderId || !token) {
    onStateChange?.('error');
    onError?.({
      status: !token ? 401 : 400,
      message: !token
        ? 'Authentication required. Please sign in to track this order.'
        : 'Order ID is required.',
    });
    return { abort: stopAll };
  }

  void openStream(false);

  return {
    abort: stopAll,
  };
}
