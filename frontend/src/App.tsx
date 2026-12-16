import { Link, Outlet } from 'react-router';

export function App() {
  return (
    <>
      <header className="app-header">
        <Link to="/" className="app-title">
          Ledger &amp; Payments
        </Link>
      </header>
      <main>
        <Outlet />
      </main>
    </>
  );
}
