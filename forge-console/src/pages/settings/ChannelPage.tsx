import { Tabs } from 'antd';
import { PageHeader } from '@/components/PageHeader';
import { FeishuChannelPanel } from './FeishuChannelPanel';
import { WeComChannelPanel } from './WeComChannelPanel';

/**
 * 渠道配置页：飞书与企业微信各自独立配置与自检，共用租户级凭据加密与权限规则。
 */
export function ChannelPage() {
  return (
    <div>
      <PageHeader
        title="渠道配置"
        description="按租户接入企业 IM：密钥加密保存、控制台只展示掩码；缺少真实凭据时渠道保持安全禁用。"
      />
      <Tabs
        items={[
          {
            key: 'feishu',
            label: '飞书',
            children: <FeishuChannelPanel />,
          },
          {
            key: 'wecom',
            label: '企业微信',
            children: <WeComChannelPanel />,
          },
        ]}
      />
    </div>
  );
}
