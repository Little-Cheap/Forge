import { useEffect, useRef } from 'react';
import * as echarts from 'echarts/core';
import type { EChartsCoreOption } from 'echarts/core';
import { BarChart, LineChart } from 'echarts/charts';
import { GridComponent, TooltipComponent } from 'echarts/components';
import { CanvasRenderer } from 'echarts/renderers';

echarts.use([LineChart, BarChart, GridComponent, TooltipComponent, CanvasRenderer]);

interface EmptyChartProps {
  type: 'line' | 'bar';
  label?: string;
}

function buildOption(type: 'line' | 'bar'): EChartsCoreOption {
  return {
    animation: false,
    grid: { left: 44, right: 20, top: 18, bottom: 28 },
    tooltip: { show: false },
    xAxis: {
      type: 'category',
      data: [],
      axisLine: { lineStyle: { color: '#e5e9f2' } },
      axisLabel: { color: '#94a3b8', fontSize: 11 },
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: 100,
      axisLabel: { color: '#94a3b8', fontSize: 11 },
      splitLine: { lineStyle: { color: '#eef1f7' } },
    },
    series:
      type === 'line'
        ? [{ type: 'line', data: [], showSymbol: false }]
        : [{ type: 'bar', data: [], barMaxWidth: 28 }],
  };
}

export function EmptyChart({ type, label = '暂无数据 · 指标接口待接入' }: EmptyChartProps) {
  const containerRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const container = containerRef.current;
    if (!container) {
      return;
    }
    const chart = echarts.init(container);
    chart.setOption(buildOption(type));
    const observer = new ResizeObserver(() => chart.resize());
    observer.observe(container);
    return () => {
      observer.disconnect();
      chart.dispose();
    };
  }, [type]);

  return (
    <div className="chart-wrap">
      <div ref={containerRef} className="chart-canvas" />
      <div className="chart-empty-label">{label}</div>
    </div>
  );
}
