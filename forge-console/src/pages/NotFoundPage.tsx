import { Button } from 'antd';
import { useNavigate } from 'react-router-dom';
import { EmptyState } from '@/components/StateBlocks';

export function NotFoundPage() {
  const navigate = useNavigate();
  return (
    <div className="card-surface page-card">
      <EmptyState
        title="页面不存在"
        description="你访问的地址没有对应的控制台页面，可能是链接过期或路由尚未实现。"
        action={
          <Button type="primary" onClick={() => navigate('/ask')}>
            返回问答工作台
          </Button>
        }
      />
    </div>
  );
}
