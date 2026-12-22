import { Link } from 'react-router-dom';

export default function NotFoundPage() {
  return (
    <div className="space-y-4 py-12 text-center">
      <h1 className="text-4xl font-bold text-white">404</h1>
      <p className="text-slate-400">The page you requested does not exist.</p>
      <Link
        to="/"
        className="inline-block rounded-lg bg-slate-800 px-4 py-2 text-sm font-medium text-slate-100 hover:bg-slate-700"
      >
        Back to Home
      </Link>
    </div>
  );
}
