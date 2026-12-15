import { useState } from 'react';
import { CloudSyncOutlined, PlusOutlined } from '@ant-design/icons';
import { Button, Card, Space, Table, Tabs, Tag, Tooltip } from 'antd';
import type { TableColumnsType } from 'antd';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, NotImplementedNotice } from '@/components/StateBlocks';

interface DocumentRow {
  id: string;
}

const STATS = [
  { label: '文档总数', hint: '接入后展示文档数与分块数' },
  { label: '解析失败', hint: '失败必须给原因与重试' },
  { label: '即将过期（30 天）', hint: '过期前提醒责任人' },
  { label: '待审核草稿', hint: '来自工单反哺与手写' },
];

const DOC_COLUMNS: TableColumnsType<DocumentRow> = [
  { title: '文档', dataIndex: 'id', key: 'id', width: 300 },
  { title: '来源', key: 'source', width: 96 },
  { title: '解析状态', key: 'parseStatus', width: 160 },
  { title: '分块', key: 'chunkCount', width: 72 },
  { title: '近 30 天命中', key: 'hitCount', width: 108 },
  { title: '有帮助率', key: 'helpfulRate', width: 96 },
  { title: '生效 / 过期', key: 'timeline', width: 148 },
  { title: '更新时间', key: 'updatedAt', width: 120 },
];

const TAB_EMPTY: Record<string, { title: string; desc: string; endpoint: string }> = {
  review: {
    title: '暂无待审核草稿',
    desc: '工单标记知识缺口后会生成草稿，审核通过才可上线；接口接入前不展示模拟草稿。',
    endpoint: 'GET /api/v1/knowledge-drafts?status=pending_review',
  },
  gaps: {
    title: '暂无知识缺口',
    desc: '无命中与低置信问题会聚合到缺口榜，并可一键建草稿。',
    endpoint: 'GET /api/v1/knowledge-gaps',
  },
  expiry: {
    title: '暂无过期巡检任务',
    desc: '接入后按文档 expireAt 展示即将过期与已过期文档，并通知责任人。',
    endpoint: 'GET /api/v1/documents?expiringWithinDays=30',
  },
  changes: {
    title: '暂无变更记录',
    desc: '上传、重新解析、上下线与版本覆盖都会留痕，并可从审计日志追溯。',
    endpoint: 'GET /api/v1/documents/{id}/versions',
  },
};

export function KnowledgePage() {
  const [activeTab, setActiveTab] = useState('documents');

  return (
    <div>
      <PageHeader
        title="知识库"
        description="可见范围在检索阶段生效：不可见的文档不会出现在答案与引用中，也不会泄露标题。危险操作需展示影响面并二次确认。"
        actions={
          <Space wrap>
            <Tooltip title="知识库接口尚未接入">
              <Button icon={<CloudSyncOutlined />} disabled>
                同步在线文档
              </Button>
            </Tooltip>
            <Tooltip title="知识库接口尚未接入">
              <Button type="primary" icon={<PlusOutlined />} disabled>
                新建知识库
              </Button>
            </Tooltip>
          </Space>
        }
      />

      <NotImplementedNotice
        feature="知识库、文档与解析"
        endpoint="GET /api/v1/knowledge-bases、GET /api/v1/documents"
        milestone="M5 知识库"
        extra={<span>库列表、健康度、文档解析状态与分块预览均保持空状态，不伪造文档或命中数据。</span>}
      />

      <div className="stat-grid mt16">
        {STATS.map((item) => (
          <div className="stat" key={item.label}>
            <div className="k">{item.label}</div>
            <div className="v muted-value">—</div>
            <div className="d">{item.hint}</div>
          </div>
        ))}
      </div>

      <Card className="surface-card mt16" title="知识库列表" extra={<Tag>0 个知识库</Tag>}>
        <EmptyState
          title="还没有知识库"
          description="先创建知识库并设置可见范围与责任人，再上传文档或接入在线文档。接口接入前不会展示示例知识库。"
          endpoint="GET /api/v1/knowledge-bases"
          action={
            <Button type="primary" disabled>
              新建知识库（接口待接入）
            </Button>
          }
        />
      </Card>

      <Card
        className="surface-card mt16"
        title={
          <Space>
            <span>文档</span>
            <Tag>0 份</Tag>
          </Space>
        }
        extra={
          <Space wrap>
            <Button size="small" disabled>
              批量上传
            </Button>
            <Button size="small" disabled>
              导出清单
            </Button>
          </Space>
        }
        styles={{ body: { padding: 0 } }}
      >
        <Tabs
          className="knowledge-tabs"
          activeKey={activeTab}
          onChange={setActiveTab}
          items={[
            {
              key: 'documents',
              label: '文档（0）',
              children: (
                <>
                  <Table<DocumentRow>
                    rowKey="id"
                    columns={DOC_COLUMNS}
                    dataSource={[]}
                    pagination={false}
                    scroll={{ x: 1100 }}
                    locale={{
                      emptyText: (
                        <EmptyState
                          title="暂无文档"
                          description="文档接口尚未实现。接入后会展示解析状态、分块数、命中次数、有帮助率与生效/过期时间。"
                          endpoint="GET /api/v1/documents?kbId="
                        />
                      ),
                    }}
                  />
                  <div className="table-foot">
                    <span>共 0 份文档 · 0 个分块 · 解析成功率 —</span>
                    <Space size={6}>
                      <Button size="small" disabled>
                        上一页
                      </Button>
                      <Tag>1 / 1</Tag>
                      <Button size="small" disabled>
                        下一页
                      </Button>
                    </Space>
                  </div>
                </>
              ),
            },
            {
              key: 'review',
              label: '待审核草稿（0）',
              children: (
                <div className="tab-empty">
                  <EmptyState
                    title={TAB_EMPTY.review.title}
                    description={TAB_EMPTY.review.desc}
                    endpoint={TAB_EMPTY.review.endpoint}
                  />
                </div>
              ),
            },
            {
              key: 'gaps',
              label: '知识缺口（0）',
              children: (
                <div className="tab-empty">
                  <EmptyState
                    title={TAB_EMPTY.gaps.title}
                    description={TAB_EMPTY.gaps.desc}
                    endpoint={TAB_EMPTY.gaps.endpoint}
                  />
                </div>
              ),
            },
            {
              key: 'expiry',
              label: '过期巡检（0）',
              children: (
                <div className="tab-empty">
                  <EmptyState
                    title={TAB_EMPTY.expiry.title}
                    description={TAB_EMPTY.expiry.desc}
                    endpoint={TAB_EMPTY.expiry.endpoint}
                  />
                </div>
              ),
            },
            {
              key: 'changes',
              label: '变更记录',
              children: (
                <div className="tab-empty">
                  <EmptyState
                    title={TAB_EMPTY.changes.title}
                    description={TAB_EMPTY.changes.desc}
                    endpoint={TAB_EMPTY.changes.endpoint}
                  />
                </div>
              ),
            },
          ]}
        />
      </Card>
    </div>
  );
}
