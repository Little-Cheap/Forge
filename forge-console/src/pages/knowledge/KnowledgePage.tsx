import { useEffect, useMemo, useRef, useState } from 'react';
import type { ChangeEvent } from 'react';
import {
  CloudSyncOutlined,
  DeleteOutlined,
  EyeOutlined,
  PlusOutlined,
  ReloadOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import {
  Alert,
  App,
  Button,
  Card,
  Descriptions,
  Drawer,
  Form,
  Input,
  Modal,
  Popconfirm,
  Select,
  Space,
  Table,
  Tag,
  Tooltip,
} from 'antd';
import type { TableColumnsType } from 'antd';
import { describeApiError } from '@/api/client';
import {
  useCreateKnowledgeBase,
  useDeleteDocument,
  useDeleteKnowledgeBase,
  useDocumentDetail,
  useDocuments,
  useGatewayStatus,
  useKnowledgeBases,
  useReindexDocument,
  useUploadDocument,
} from '@/api/queries';
import type { CreateKnowledgeBaseRequest, DocumentView, KnowledgeBaseView } from '@/api/types';
import { PageHeader } from '@/components/PageHeader';
import { EmptyState, ErrorState } from '@/components/StateBlocks';
import { formatDateTime, formatRelative } from '@/lib/format';

const STATUS_META: Record<string, { color: string; label: string }> = {
  pending: { color: 'default', label: '待解析' },
  parsing: { color: 'processing', label: '解析中' },
  ready: { color: 'success', label: '已就绪' },
  partial_failed: { color: 'warning', label: '部分失败' },
  failed: { color: 'error', label: '失败' },
  offline: { color: 'default', label: '已下线' },
};

const MAX_UPLOAD_BYTES = 5 * 1024 * 1024;

export function KnowledgePage() {
  const { message: toast } = App.useApp();
  const knowledgeBases = useKnowledgeBases();
  const gateway = useGatewayStatus();
  const createKnowledgeBase = useCreateKnowledgeBase();
  const deleteKnowledgeBase = useDeleteKnowledgeBase();
  const uploadDocument = useUploadDocument();
  const reindexDocument = useReindexDocument();
  const deleteDocument = useDeleteDocument();

  const [selectedKbId, setSelectedKbId] = useState<string>();
  const [createOpen, setCreateOpen] = useState(false);
  const [detailId, setDetailId] = useState<string>();
  const [form] = Form.useForm<CreateKnowledgeBaseRequest>();
  const fileInputRef = useRef<HTMLInputElement>(null);

  const knowledgeBaseItems = useMemo(() => knowledgeBases.data ?? [], [knowledgeBases.data]);
  const selectedKb = knowledgeBaseItems.find((item) => item.id === selectedKbId);
  const documentsQuery = useDocuments(selectedKbId);
  const detailQuery = useDocumentDetail(detailId);
  const documents = documentsQuery.data?.items ?? [];

  useEffect(() => {
    if (!selectedKbId && knowledgeBaseItems.length > 0) {
      setSelectedKbId(knowledgeBaseItems[0].id);
    }
  }, [knowledgeBaseItems, selectedKbId]);

  const mockMode = gateway.data?.mock ?? false;
  const failedCount = documents.filter((item) => item.status === 'failed' || item.status === 'partial_failed').length;
  const readyCount = documents.filter((item) => item.status === 'ready').length;

  const handleCreate = async (values: CreateKnowledgeBaseRequest) => {
    try {
      const created = await createKnowledgeBase.mutateAsync(values);
      setCreateOpen(false);
      form.resetFields();
      setSelectedKbId(created.id);
      toast.success(`知识库「${created.name}」已创建`);
    } catch (error) {
      toast.error(`创建知识库失败：${describeApiError(error).detail}`);
    }
  };

  const handleDeleteKb = async (kb: KnowledgeBaseView) => {
    try {
      await deleteKnowledgeBase.mutateAsync(kb.id);
      if (selectedKbId === kb.id) {
        setSelectedKbId(undefined);
      }
      toast.success(`知识库「${kb.name}」已停用并下线其文档`);
    } catch (error) {
      toast.error(`删除失败：${describeApiError(error).detail}`);
    }
  };

  const handleFileChange = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file || !selectedKbId) {
      return;
    }
    if (!/\.(txt|md)$/i.test(file.name)) {
      toast.error('文件类型不支持：P1 仅支持 .txt 与 .md 文档');
      return;
    }
    if (file.size > MAX_UPLOAD_BYTES) {
      toast.error('文件过大：单个文档不能超过 5 MB');
      return;
    }
    try {
      const document = await uploadDocument.mutateAsync({ kbId: selectedKbId, file });
      if (document.status === 'failed') {
        toast.warning(`文档已登记，但解析或向量化失败：${document.error ?? '请检查模型网关与文档内容后重建索引'}`);
      } else {
        toast.success(`「${document.title}」已解析为 ${document.chunkCount} 个分块`);
      }
    } catch (error) {
      toast.error(`上传失败：${describeApiError(error).detail}`);
    }
  };

  const handleReindex = async (documentId: string) => {
    try {
      const document = await reindexDocument.mutateAsync(documentId);
      if (document.status === 'failed') {
        toast.warning(`重建索引失败：${document.error ?? '请稍后重试'}`);
      } else {
        toast.success(`已重建索引：${document.chunkCount} 个分块`);
      }
    } catch (error) {
      toast.error(`重建索引失败：${describeApiError(error).detail}`);
    }
  };

  const handleDeleteDocument = async (document: DocumentView) => {
    try {
      await deleteDocument.mutateAsync({ documentId: document.id, kbId: document.kbId });
      if (detailId === document.id) {
        setDetailId(undefined);
      }
      toast.success(`文档「${document.title}」已下线`);
    } catch (error) {
      toast.error(`删除文档失败：${describeApiError(error).detail}`);
    }
  };

  const kbColumns: TableColumnsType<KnowledgeBaseView> = [
    {
      title: '知识库',
      key: 'name',
      render: (_, record) => (
        <div>
          <b>{record.name}</b>
          <div className="muted">{record.description ?? record.key}</div>
        </div>
      ),
    },
    {
      title: '可见范围',
      dataIndex: 'visibility',
      key: 'visibility',
      width: 110,
      render: (value: string) => (
        <Tag color={value === 'admins' ? 'purple' : 'blue'} bordered={false}>
          {value === 'admins' ? '仅管理员' : '全员'}
        </Tag>
      ),
    },
    { title: '文档', dataIndex: 'docCount', key: 'docCount', width: 72 },
    { title: '分块', dataIndex: 'chunkCount', key: 'chunkCount', width: 80 },
    {
      title: '最近更新',
      dataIndex: 'updatedAt',
      key: 'updatedAt',
      width: 120,
      render: (value: string | null) => formatRelative(value),
    },
    {
      title: '操作',
      key: 'actions',
      width: 90,
      render: (_, record) => (
        <Popconfirm
          title={`删除知识库「${record.name}」？`}
          description={`将下线 ${record.docCount} 份文档并删除 ${record.chunkCount} 个分块，检索立即不可见。`}
          okText="确认删除"
          okButtonProps={{ danger: true }}
          cancelText="取消"
          onConfirm={() => void handleDeleteKb(record)}
        >
          <Button size="small" type="text" danger icon={<DeleteOutlined />} />
        </Popconfirm>
      ),
    },
  ];

  const documentColumns: TableColumnsType<DocumentView> = [
    {
      title: '文档',
      key: 'title',
      render: (_, record) => (
        <div>
          <b>{record.title}</b>
          <div className="muted">
            v{record.version} · {record.sourceType} · {record.contentLength.toLocaleString()} 字符
          </div>
        </div>
      ),
    },
    {
      title: '解析状态',
      dataIndex: 'status',
      key: 'status',
      width: 130,
      render: (status: string, record) => {
        const meta = STATUS_META[status] ?? { color: 'default', label: status };
        const tag = <Tag color={meta.color}>{meta.label}</Tag>;
        return record.error ? (
          <Tooltip title={record.error}>
            <span>{tag}</span>
          </Tooltip>
        ) : (
          tag
        );
      },
    },
    { title: '分块', dataIndex: 'chunkCount', key: 'chunkCount', width: 72 },
    { title: 'Token 估算', dataIndex: 'tokenCount', key: 'tokenCount', width: 100 },
    {
      title: '更新时间',
      dataIndex: 'updatedAt',
      key: 'updatedAt',
      width: 130,
      render: (value: string | null) => formatDateTime(value),
    },
    {
      title: '操作',
      key: 'actions',
      width: 190,
      render: (_, record) => (
        <Space size={4}>
          <Button size="small" type="text" icon={<EyeOutlined />} onClick={() => setDetailId(record.id)}>
            分块
          </Button>
          <Button
            size="small"
            type="text"
            icon={<ReloadOutlined />}
            loading={reindexDocument.isPending}
            onClick={() => void handleReindex(record.id)}
          >
            重建索引
          </Button>
          <Popconfirm
            title={`删除文档「${record.title}」？`}
            description={`将移除 ${record.chunkCount} 个分块并立即停止被检索。`}
            okText="删除"
            okButtonProps={{ danger: true }}
            cancelText="取消"
            onConfirm={() => void handleDeleteDocument(record)}
          >
            <Button size="small" type="text" danger icon={<DeleteOutlined />} />
          </Popconfirm>
        </Space>
      ),
    },
  ];

  return (
    <div>
      <PageHeader
        title="知识库"
        description="上传 txt/md → 解析分块 → 向量化写入 pgvector；检索按租户与可见范围在 SQL 阶段过滤，不可见文档不会出现在引用中。"
        actions={
          <Space wrap>
            {gateway.data ? (
              <Tooltip title={gateway.data.note}>
                <Tag color={mockMode ? 'orange' : 'green'} bordered={false}>
                  {mockMode ? 'Mock 向量化' : '真实向量化'}
                </Tag>
              </Tooltip>
            ) : null}
            <Tooltip title="在线文档同步将在 P2 接入">
              <Button icon={<CloudSyncOutlined />} disabled>
                同步在线文档
              </Button>
            </Tooltip>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreateOpen(true)}>
              新建知识库
            </Button>
          </Space>
        }
      />

      {mockMode ? (
        <Alert
          className="state-alert"
          type="warning"
          showIcon
          message="当前向量化使用本地 Mock Embedding"
          description="字符 n-gram 哈希向量可跑通检索链路但不具备语义能力；配置模型密钥后自动切换为 OpenAI 兼容 embedding。"
        />
      ) : null}

      <div className="stat-grid mt16">
        <div className="stat">
          <div className="k">知识库</div>
          <div className="v">{knowledgeBaseItems.length}</div>
          <div className="d">当前租户可见</div>
        </div>
        <div className="stat">
          <div className="k">文档总数</div>
          <div className="v">{documents.length}</div>
          <div className="d">已就绪 {readyCount} 份</div>
        </div>
        <div className="stat">
          <div className="k">分块总数</div>
          <div className="v">{selectedKb?.chunkCount ?? 0}</div>
          <div className="d">写入 pgvector</div>
        </div>
        <div className="stat">
          <div className="k">解析失败</div>
          <div className="v">{failedCount}</div>
          <div className="d">可查看原因并重建索引</div>
        </div>
      </div>

      <Card className="surface-card mt16" title="知识库列表" extra={<Tag>{knowledgeBaseItems.length} 个</Tag>}>
        {knowledgeBases.isLoading ? (
          <div className="panel-loading">加载中…</div>
        ) : knowledgeBases.isError ? (
          <ErrorState error={knowledgeBases.error} onRetry={() => void knowledgeBases.refetch()} />
        ) : knowledgeBaseItems.length === 0 ? (
          <EmptyState
            title="还没有知识库"
            description="先创建知识库并设置可见范围，再上传 txt/md 文档。创建后立即可用于问答检索。"
            endpoint="POST /api/v1/knowledge-bases"
            action={
              <Button type="primary" onClick={() => setCreateOpen(true)}>
                新建知识库
              </Button>
            }
          />
        ) : (
          <Table<KnowledgeBaseView>
            rowKey="id"
            size="middle"
            columns={kbColumns}
            dataSource={knowledgeBaseItems}
            pagination={false}
            rowClassName={(record) => (record.id === selectedKbId ? 'row-active' : '')}
            onRow={(record) => ({
              onClick: () => setSelectedKbId(record.id),
            })}
          />
        )}
      </Card>

      <Card
        className="surface-card mt16"
        title={
          <Space wrap>
            <span>{selectedKb ? `文档 · ${selectedKb.name}` : '文档'}</span>
            {selectedKb ? <Tag>{documents.length} 份</Tag> : null}
            {selectedKb ? (
              <Tag color={selectedKb.visibility === 'admins' ? 'purple' : 'blue'} bordered={false}>
                {selectedKb.visibility === 'admins' ? '仅管理员可见' : '全员可见'}
              </Tag>
            ) : null}
          </Space>
        }
        extra={
          <Space wrap>
            <input ref={fileInputRef} type="file" accept=".txt,.md" hidden onChange={(event) => void handleFileChange(event)} />
            <Button
              type="primary"
              icon={<UploadOutlined />}
              disabled={!selectedKb}
              loading={uploadDocument.isPending}
              onClick={() => fileInputRef.current?.click()}
            >
              上传 txt/md
            </Button>
          </Space>
        }
        styles={{ body: { padding: 0 } }}
      >
        {!selectedKb ? (
          <div className="tab-empty">
            <EmptyState title="先选择一个知识库" description="从上方列表选择知识库后，可上传文档、查看解析状态与分块。" />
          </div>
        ) : documentsQuery.isLoading ? (
          <div className="panel-loading">加载文档…</div>
        ) : documentsQuery.isError ? (
          <div className="tab-empty">
            <ErrorState error={documentsQuery.error} onRetry={() => void documentsQuery.refetch()} />
          </div>
        ) : (
          <Table<DocumentView>
            rowKey="id"
            columns={documentColumns}
            dataSource={documents}
            pagination={false}
            scroll={{ x: 900 }}
            locale={{
              emptyText: (
                <EmptyState
                  title="暂无文档"
                  description="点击「上传 txt/md」开始摄取；解析成功后状态变为「已就绪」，即可被问答检索。"
                  endpoint="POST /api/v1/documents"
                />
              ),
            }}
          />
        )}
        <div className="table-foot">
          <span>
            共 {documents.length} 份文档 · {documents.reduce((sum, item) => sum + item.chunkCount, 0)} 个分块 ·
            上传上限 5 MB（P1 仅 txt/md）
          </span>
        </div>
      </Card>

      <Modal
        title="新建知识库"
        open={createOpen}
        okText="创建"
        cancelText="取消"
        confirmLoading={createKnowledgeBase.isPending}
        onOk={() => form.submit()}
        onCancel={() => {
          setCreateOpen(false);
          form.resetFields();
        }}
      >
        <Form<CreateKnowledgeBaseRequest>
          form={form}
          layout="vertical"
          initialValues={{ visibility: 'tenant' }}
          onFinish={(values) => void handleCreate(values)}
        >
          <Form.Item
            name="name"
            label="名称"
            rules={[{ required: true, message: '请输入知识库名称' }, { max: 120 }]}
          >
            <Input placeholder="例如：人事制度库" />
          </Form.Item>
          <Form.Item name="description" label="用途说明" rules={[{ max: 500 }]}>
            <Input.TextArea
              rows={3}
              placeholder="会展示给提问者，帮助判断该知识库是否适合当前问题"
            />
          </Form.Item>
          <Form.Item name="visibility" label="可见范围" rules={[{ required: true }]}>
            <Select
              options={[
                { value: 'tenant', label: '全员（租户内所有用户可检索）' },
                { value: 'admins', label: '仅管理员（租户管理员与 Agent 开发者）' },
              ]}
            />
          </Form.Item>
          <Alert
            type="info"
            showIcon
            message="P1 可见范围仅支持「全员 / 仅管理员」"
            description="指定用户组与文档级 ACL 将在 IAM 接入后补齐；当前不会放宽到租户之外。"
          />
        </Form>
      </Modal>

      <Drawer
        title={detailQuery.data ? `分块预览 · ${detailQuery.data.document.title}` : '分块预览'}
        placement="right"
        width={560}
        open={Boolean(detailId)}
        onClose={() => setDetailId(undefined)}
      >
        {detailQuery.isLoading ? (
          <div className="panel-loading">加载分块…</div>
        ) : detailQuery.isError ? (
          <ErrorState error={detailQuery.error} onRetry={() => void detailQuery.refetch()} />
        ) : detailQuery.data ? (
          <div className="chunk-drawer">
            <Descriptions size="small" column={2} bordered>
              <Descriptions.Item label="状态">
                <Tag color={STATUS_META[detailQuery.data.document.status]?.color ?? 'default'}>
                  {STATUS_META[detailQuery.data.document.status]?.label ?? detailQuery.data.document.status}
                </Tag>
              </Descriptions.Item>
              <Descriptions.Item label="分块数">{detailQuery.data.document.chunkCount}</Descriptions.Item>
              <Descriptions.Item label="字符数">{detailQuery.data.document.contentLength}</Descriptions.Item>
              <Descriptions.Item label="更新时间">{formatDateTime(detailQuery.data.document.updatedAt)}</Descriptions.Item>
            </Descriptions>
            {detailQuery.data.document.error ? (
              <Alert className="mt16" type="error" showIcon message="解析失败原因" description={detailQuery.data.document.error} />
            ) : null}
            <Space className="mt16">
              <Button
                icon={<ReloadOutlined />}
                loading={reindexDocument.isPending}
                onClick={() => void handleReindex(detailQuery.data!.document.id)}
              >
                重建索引
              </Button>
              <Popconfirm
                title="删除该文档？"
                description="将移除全部分块并停止被检索。"
                okText="删除"
                okButtonProps={{ danger: true }}
                cancelText="取消"
                onConfirm={() => void handleDeleteDocument(detailQuery.data!.document)}
              >
                <Button danger icon={<DeleteOutlined />}>
                  下线文档
                </Button>
              </Popconfirm>
            </Space>
            <div className="chunk-list">
              {detailQuery.data.chunks.length === 0 ? (
                <EmptyState title="暂无分块" description="文档尚未解析成功或已下线。" />
              ) : (
                detailQuery.data.chunks.map((chunk) => (
                  <Card key={chunk.id} size="small" title={`#${chunk.seq + 1} · ${chunk.tokenCount} tokens`}>
                    <div className="chunk-content">{chunk.content}</div>
                  </Card>
                ))
              )}
            </div>
          </div>
        ) : null}
      </Drawer>
    </div>
  );
}
