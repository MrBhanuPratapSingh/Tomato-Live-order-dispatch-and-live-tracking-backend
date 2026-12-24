const ORDER_STATUS_STYLES = {
  PLACED: 'border-sky-200 bg-sky-50 text-sky-700',
  ACCEPTED: 'border-indigo-200 bg-indigo-50 text-indigo-700',
  READY: 'border-amber-200 bg-amber-50 text-amber-700',
  PICKED_UP: 'border-orange-200 bg-orange-50 text-orange-700',
  DELIVERED: 'border-emerald-200 bg-emerald-50 text-emerald-700',
  CANCELLED: 'border-rose-200 bg-rose-50 text-rose-700',
};

const PAYMENT_STATUS_STYLES = {
  PENDING: 'border-amber-200 bg-amber-50 text-amber-700',
  PAID: 'border-emerald-200 bg-emerald-50 text-emerald-700',
  REFUND_PENDING: 'border-rose-200 bg-rose-50 text-rose-700',
};

export function OrderStatusBadge({ status }) {
  if (!status) {
    return (
      <span className="inline-flex items-center rounded-full border border-slate-200 bg-slate-50 px-2.5 py-0.5 text-xs font-medium text-slate-600">
        Unknown
      </span>
    );
  }
  const classes = ORDER_STATUS_STYLES[status] || 'border-slate-200 bg-slate-100 text-slate-700';
  return (
    <span
      className={`inline-flex items-center rounded-full border px-2.5 py-0.5 text-[11px] font-semibold tracking-wide ${classes}`}
    >
      {status.replace(/_/g, ' ')}
    </span>
  );
}

export function PaymentStatusBadge({ status }) {
  if (!status) {
    return null;
  }
  const classes = PAYMENT_STATUS_STYLES[status] || 'border-slate-200 bg-slate-100 text-slate-700';
  return (
    <span
      className={`inline-flex items-center rounded-full border px-2.5 py-0.5 text-[11px] font-semibold tracking-wide ${classes}`}
    >
      {status.replace(/_/g, ' ')}
    </span>
  );
}

export function RoleBadge({ role }) {
  if (!role) {
    return null;
  }
  return (
    <span className="inline-flex items-center rounded-md border border-slate-200 bg-slate-100 px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide text-slate-600">
      {role}
    </span>
  );
}
