import { render, screen } from '@testing-library/react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { expect, test } from 'vitest';
import { routes } from './routes';

test('shows the app title', () => {
  render(<RouterProvider router={createMemoryRouter(routes)} />);

  expect(screen.getByRole('banner').textContent).toBe('Ledger & Payments');
});
