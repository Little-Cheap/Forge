import { Navigate, RouterProvider, createBrowserRouter } from 'react-router-dom';
import { AppShell } from '@/components/AppShell';
import { AppDetailPage } from '@/pages/apps/AppDetailPage';
import { AppsPage } from '@/pages/apps/AppsPage';
import { AgentsPage } from '@/pages/agents/AgentsPage';
import { RunDetailPage } from '@/pages/agents/RunDetailPage';
import { RunsPage } from '@/pages/agents/RunsPage';
import { TeamsPage } from '@/pages/teams/TeamsPage';
import { ApprovalsPage } from '@/pages/mcp/ApprovalsPage';
import { McpServersPage } from '@/pages/mcp/McpServersPage';
import { ToolInvocationsPage } from '@/pages/mcp/ToolInvocationsPage';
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
      { path: 'agents', element: <AgentsPage /> },
      { path: 'teams', element: <TeamsPage /> },
      { path: 'runs', element: <RunsPage /> },
      { path: 'runs/:id', element: <RunDetailPage /> },
      { path: 'mcp/servers', element: <McpServersPage /> },
      { path: 'mcp/approvals', element: <ApprovalsPage /> },
      { path: 'mcp/invocations', element: <ToolInvocationsPage /> },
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
