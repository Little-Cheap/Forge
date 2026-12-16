import { Navigate, RouterProvider, createBrowserRouter } from 'react-router-dom';
import { AppShell } from '@/components/AppShell';
import { AppDetailPage } from '@/pages/apps/AppDetailPage';
import { AppsPage } from '@/pages/apps/AppsPage';
import { AskPage } from '@/pages/ask/AskPage';
import { KnowledgePage } from '@/pages/knowledge/KnowledgePage';
import { QualityPage } from '@/pages/analytics/QualityPage';
import { ReportCenterPage } from '@/pages/reports/ReportCenterPage';
import { AuditPage } from '@/pages/settings/AuditPage';
import { ChannelPage } from '@/pages/settings/ChannelPage';
import { FeatureFlagsPage } from '@/pages/settings/FeatureFlagsPage';
import { TenantPage } from '@/pages/settings/TenantPage';
import { TicketDetailPage } from '@/pages/tickets/TicketDetailPage';
import { TicketsPage } from '@/pages/tickets/TicketsPage';
import { NotFoundPage } from '@/pages/NotFoundPage';

const router = createBrowserRouter([
  {
    path: '/',
    element: <AppShell />,
    children: [
      { index: true, element: <Navigate to="/ask" replace /> },
      { path: 'apps', element: <AppsPage /> },
      { path: 'apps/:id', element: <AppDetailPage /> },
      { path: 'ask', element: <AskPage /> },
      { path: 'service/tickets', element: <TicketsPage /> },
      { path: 'service/tickets/:id', element: <TicketDetailPage /> },
      { path: 'knowledge', element: <KnowledgePage /> },
      { path: 'analytics/quality', element: <QualityPage /> },
      { path: 'analytics/reports', element: <ReportCenterPage /> },
      { path: 'settings/tenant', element: <TenantPage /> },
      { path: 'settings/channels', element: <ChannelPage /> },
      { path: 'settings/audit', element: <AuditPage /> },
      { path: 'settings/feature-flags', element: <FeatureFlagsPage /> },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
]);

export function App() {
  return <RouterProvider router={router} />;
}
