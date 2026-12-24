import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { apiClient } from '../api/client.js';
import { AlertIcon, ArrowRightIcon, ShieldIcon, SupportIcon } from '../components/Icons.jsx';
import { OrderStatusBadge, PaymentStatusBadge } from '../components/StatusBadge.jsx';
import { useAuth } from '../context/AuthContext.jsx';
import { upsertRecentOrder } from '../utils/recentOrders.js';

const SUGGESTED_QUESTIONS = [
  'Where is my order?',
  'Why is my order late?',
  'What is my payment status?',
  'Has a rider been assigned?',
];

export default function SupportPage() {
  const { isAuthenticated, user } = useAuth();
  const [orderId, setOrderId] = useState('');
  const [question, setQuestion] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState(null);
  const [result, setResult] = useState(null);
  const requestEpochRef = useRef(0);
  const abortControllerRef = useRef(null);
  const activeUserId = isAuthenticated ? user?.userId : null;

  const isAllowedRole = isAuthenticated && (user?.role === 'CUSTOMER' || user?.role === 'ADMIN');
  const isAdmin = user?.role === 'ADMIN';

  const abortPendingRequest = useCallback(() => {
    requestEpochRef.current += 1;
    if (abortControllerRef.current) {
      abortControllerRef.current.abort();
      abortControllerRef.current = null;
    }
  }, []);

  useEffect(() => {
    abortPendingRequest();
    setOrderId('');
    setQuestion('');
    setResult(null);
    setError(null);
    setSubmitting(false);
    return () => {
      abortPendingRequest();
    };
  }, [activeUserId, abortPendingRequest]);

  const handleSubmit = async (e) => {
    e.preventDefault();
    setError(null);
    const trimmedQuestion = question.trim();
    const trimmedOrderId = orderId.trim();

    if (!trimmedQuestion) {
      setError('Please enter a question.');
      return;
    }
    if (trimmedQuestion.length > 500) {
      setError('Question must not exceed 500 characters.');
      return;
    }
    if (isAdmin && !trimmedOrderId) {
      setError('ADMIN accounts must specify an order ID explicitly.');
      return;
    }

    abortPendingRequest();
    const requestEpoch = requestEpochRef.current;
    const ownerUserId = activeUserId;
    const controller = new AbortController();
    abortControllerRef.current = controller;

    setSubmitting(true);
    try {
      const payload = {
        question: trimmedQuestion,
      };
      if (trimmedOrderId) {
        payload.orderId = trimmedOrderId;
      }
      const response = await apiClient.post('/api/support/ask', payload, {
        signal: controller.signal,
      });
      if (requestEpochRef.current !== requestEpoch) {
        return;
      }
      setResult(response.data);
      if (ownerUserId && response.data?.orderId) {
        upsertRecentOrder(
          {
            orderId: response.data.orderId,
            status: response.data.orderStatus,
            paymentStatus: response.data.paymentStatus,
            updatedAt: response.data.answeredAt || new Date().toISOString(),
          },
          ownerUserId
        );
      }
    } catch (err) {
      if (
        err?.name === 'AbortError' ||
        err?.name === 'CanceledError' ||
        err?.code === 'ERR_CANCELED' ||
        requestEpochRef.current !== requestEpoch
      ) {
        return;
      }
      setResult(null);
      setError(
        err?.response?.data?.message ||
          `Unable to get support answer (HTTP ${err?.response?.status || 'error'}).`
      );
    } finally {
      if (abortControllerRef.current === controller) {
        abortControllerRef.current = null;
      }
      if (requestEpochRef.current === requestEpoch) {
        setSubmitting(false);
      }
    }
  };

  if (!isAuthenticated) {
    return (
      <div className="mx-auto max-w-lg rounded-2xl border border-slate-200 bg-white p-8 text-center shadow-xs">
        <div className="mx-auto inline-flex h-12 w-12 items-center justify-center rounded-xl border border-slate-200 bg-slate-50 text-slate-500">
          <SupportIcon className="h-6 w-6" />
        </div>
        <h1 className="mt-4 text-lg font-bold text-slate-900">Sign in for Order Support</h1>
        <p className="mt-1.5 text-sm text-slate-600">
          Customer support answers are grounded in real order data and require JWT authentication.
        </p>
        <Link
          to="/login"
          state={{ from: '/support' }}
          className="mt-5 inline-flex items-center gap-2 rounded-xl bg-red-600 px-5 py-2.5 text-sm font-semibold text-white shadow-xs transition hover:bg-red-700"
        >
          Sign in
          <ArrowRightIcon className="h-4 w-4" />
        </Link>
      </div>
    );
  }

  if (!isAllowedRole) {
    return (
      <div className="space-y-6">
        <div className="space-y-1">
          <h1 className="text-2xl font-bold tracking-tight text-slate-900">Support</h1>
          <p className="text-sm text-slate-600">Grounded order diagnostics and delay analysis.</p>
        </div>
        <div className="flex items-start gap-3 rounded-2xl border border-amber-200 bg-amber-50 p-6 text-sm text-amber-800">
          <ShieldIcon className="mt-0.5 h-5 w-5 shrink-0 text-amber-600" />
          <div>
            <h2 className="font-bold">Access restricted</h2>
            <p className="mt-1 text-xs leading-relaxed text-amber-700">
              <code className="font-mono">POST /api/support/ask</code> is restricted to{' '}
              <code className="font-semibold">CUSTOMER</code> and{' '}
              <code className="font-semibold">ADMIN</code> accounts.
            </p>
          </div>
        </div>
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <div className="space-y-1">
        <h1 className="text-2xl font-bold tracking-tight text-slate-900">Customer Support</h1>
        <p className="text-sm text-slate-600">
          Ask grounded questions about your order status, payment, rider assignment, or delays via{' '}
          <code className="font-mono text-xs text-slate-700">POST /api/support/ask</code>.
        </p>
      </div>

      <section className="rounded-2xl border border-slate-200 bg-white p-6 shadow-xs">
        <form onSubmit={handleSubmit} className="space-y-4">
          <div>
            <label htmlFor="support-order-id" className="block text-xs font-semibold text-slate-700">
              Order ID{' '}
              <span className="font-normal text-slate-400">
                {isAdmin ? '(required for ADMIN)' : '(optional — defaults to your latest order)'}
              </span>
            </label>
            <input
              id="support-order-id"
              type="text"
              value={orderId}
              onChange={(e) => setOrderId(e.target.value)}
              required={isAdmin}
              placeholder="550e8400-e29b-41d4-a716-446655440000"
              className="mt-1.5 w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 font-mono text-sm text-slate-900 placeholder-slate-400 focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
            />
          </div>

          <div>
            <div className="flex items-center justify-between">
              <label
                htmlFor="support-question"
                className="block text-xs font-semibold text-slate-700"
              >
                Question
              </label>
              <span className="text-[11px] text-slate-400">{question.length}/500</span>
            </div>
            <textarea
              id="support-question"
              rows={3}
              required
              maxLength={500}
              value={question}
              onChange={(e) => setQuestion(e.target.value)}
              placeholder="Where is my order?"
              className="mt-1.5 w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm text-slate-900 placeholder-slate-400 focus:border-red-500 focus:outline-none focus:ring-2 focus:ring-red-100"
            />
          </div>

          <div className="flex flex-wrap gap-2">
            {SUGGESTED_QUESTIONS.map((item) => (
              <button
                key={item}
                type="button"
                onClick={() => setQuestion(item)}
                className="rounded-full border border-slate-200 bg-slate-50 px-3 py-1 text-xs font-medium text-slate-600 transition hover:border-red-200 hover:bg-red-50 hover:text-red-700"
              >
                {item}
              </button>
            ))}
          </div>

          {error ? (
            <div
              role="alert"
              className="flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-3.5 py-2.5 text-sm text-red-700"
            >
              <AlertIcon className="mt-0.5 h-4 w-4 shrink-0 text-red-600" />
              <span>{error}</span>
            </div>
          ) : null}

          <div className="flex justify-end">
            <button
              type="submit"
              disabled={submitting || !question.trim()}
              className="inline-flex items-center gap-2 rounded-xl bg-red-600 px-5 py-2.5 text-sm font-semibold text-white shadow-xs transition hover:bg-red-700 disabled:cursor-not-allowed disabled:opacity-50"
            >
              {submitting ? 'Analyzing Order...' : 'Ask Support'}
              <ArrowRightIcon className="h-4 w-4" />
            </button>
          </div>
        </form>
      </section>

      {result ? (
        <section className="space-y-5 rounded-2xl border border-slate-200 bg-white p-6 shadow-xs">
          <div className="flex flex-wrap items-start justify-between gap-3 border-b border-slate-100 pb-4">
            <div className="space-y-1.5">
              <div className="flex flex-wrap items-center gap-2">
                <OrderStatusBadge status={result.orderStatus} />
                <PaymentStatusBadge status={result.paymentStatus} />
                <span className="inline-flex items-center rounded-full border border-slate-200 bg-slate-50 px-2.5 py-0.5 text-[11px] font-semibold text-slate-600">
                  Source: {result.answerSource}
                </span>
              </div>
              <p className="font-mono text-xs text-slate-500">Order ID: {result.orderId}</p>
            </div>
            {result.orderId ? (
              <Link
                to={`/orders/${encodeURIComponent(result.orderId)}/track`}
                className="inline-flex items-center gap-1.5 rounded-lg border border-red-200 bg-red-50 px-3 py-1.5 text-xs font-semibold text-red-700 transition hover:bg-red-100"
              >
                Open Live Tracking
                <ArrowRightIcon className="h-3.5 w-3.5" />
              </Link>
            ) : null}
          </div>

          <div className="rounded-xl border border-slate-200 bg-slate-50 p-4">
            <p className="text-sm leading-relaxed text-slate-900">{result.answer}</p>
          </div>

          <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
            <div className="rounded-xl border border-slate-200 p-3.5">
              <div className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">
                ETA Phase
              </div>
              <div className="mt-1 text-sm font-semibold text-slate-900">
                {result.etaPhase || '—'}
              </div>
            </div>
            <div className="rounded-xl border border-slate-200 p-3.5">
              <div className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">
                Estimated ETA
              </div>
              <div className="mt-1 text-sm font-semibold text-slate-900">
                {result.etaMinutes != null ? `${result.etaMinutes} min` : 'Unavailable'}
              </div>
            </div>
            <div className="rounded-xl border border-slate-200 p-3.5">
              <div className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">
                Rider Presence
              </div>
              <div className="mt-1 text-sm font-semibold text-slate-900">
                {result.riderOnline ? 'Online' : 'Offline / Unassigned'}
              </div>
            </div>
            <div className="rounded-xl border border-slate-200 p-3.5">
              <div className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">
                Delay Reason
              </div>
              <div className="mt-1 font-mono text-xs font-semibold text-slate-900">
                {result.delayClassification?.reason || 'UNKNOWN'}
              </div>
            </div>
          </div>

          {result.delayClassification ? (
            <div className="space-y-2 rounded-xl border border-slate-200 p-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h3 className="text-xs font-bold uppercase tracking-wide text-slate-700">
                  Delay Classification
                </h3>
                <span className="rounded-md border border-slate-200 bg-slate-50 px-2 py-0.5 text-[11px] font-semibold text-slate-600">
                  Severity: {result.delayClassification.severity}
                </span>
              </div>
              <p className="text-xs text-slate-600">{result.delayClassification.summary}</p>
              {Array.isArray(result.delayClassification.evidence) &&
              result.delayClassification.evidence.length > 0 ? (
                <div className="flex flex-wrap gap-1.5 pt-1">
                  {result.delayClassification.evidence.map((ev) => (
                    <span
                      key={ev}
                      className="rounded-md border border-slate-200 bg-slate-50 px-2 py-0.5 font-mono text-[11px] text-slate-600"
                    >
                      {ev}
                    </span>
                  ))}
                </div>
              ) : null}
            </div>
          ) : null}

          {Array.isArray(result.toolsUsed) && result.toolsUsed.length > 0 ? (
            <div className="space-y-1.5">
              <div className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">
                Read-Only Diagnostic Tools Executed
              </div>
              <div className="flex flex-wrap gap-1.5">
                {result.toolsUsed.map((tool) => (
                  <span
                    key={tool}
                    className="rounded-full border border-emerald-200 bg-emerald-50 px-2.5 py-0.5 font-mono text-[11px] font-medium text-emerald-700"
                  >
                    {tool}
                  </span>
                ))}
              </div>
            </div>
          ) : null}
        </section>
      ) : null}
    </div>
  );
}
