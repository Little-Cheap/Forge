import { useEffect, useRef } from 'react';
import * as echarts from 'echarts/core';
import type { EChartsCoreOption } from 'echarts/core';
import { BarChart, LineChart, PieChart } from 'echarts/charts';
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components';
import { CanvasRenderer } from 'echarts/renderers';

echarts.use([LineChart, BarChart, PieChart, GridComponent, TooltipComponent, LegendComponent, CanvasRenderer]);

interface MetricChartProps {
  option: EChartsCoreOption;
  height?: number;
  empty?: boolean;
  emptyLabel?: string;
}

/** 真实指标图表：只渲染调用方传入的 option，不在组件内造数。 */
export function MetricChart({ option, height = 260, empty, emptyLabel = '当前筛选范围无数据' }: MetricChartProps) {
  const containerRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const container = containerRef.current;
    if (!container) {
      return;
    }
    const chart = echarts.init(container);
    chart.setOption({ ...option, animation: false });
    const observer = new ResizeObserver(() => chart.resize());
    observer.observe(container);
    return () => {
      observer.disconnect();
      chart.dispose();
    };
  }, [option]);

  return (
    <div className="chart-wrap" style={{ height }}>
      <div ref={containerRef} className="chart-canvas" style={{ height }} />
      {empty ? <div className="chart-empty-label">{emptyLabel}</div> : null}
    </div>
  );
}
