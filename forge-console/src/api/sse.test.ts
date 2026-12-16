import { describe, expect, it } from 'vitest';
import { parseSseBuffer } from './client';

describe('parseSseBuffer', () => {
  it('解析完整事件并保留残余片段', () => {
    const { events, rest } = parseSseBuffer(
      'id: 1\nevent: run.started\ndata: {"sessionId":"s1"}\n\nid: 2\nevent: text.delta\ndata: {"del',
    );
    expect(events).toHaveLength(1);
    expect(events[0]).toEqual({
      id: '1',
      event: 'run.started',
      data: '{"sessionId":"s1"}',
    });
    expect(rest).toContain('event: text.delta');
  });

  it('兼容 CRLF 与注释行', () => {
    const { events } = parseSseBuffer(': ping\r\n\r\nevent: text.done\r\ndata: {"text":"你好"}\r\n\r\n');
    expect(events).toHaveLength(1);
    expect(events[0].event).toBe('text.done');
    expect(events[0].data).toBe('{"text":"你好"}');
  });

  it('多行 data 使用换行连接', () => {
    const { events } = parseSseBuffer('event: note\ndata: line1\ndata: line2\n\n');
    expect(events[0].data).toBe('line1\nline2');
  });

  it('忽略空块与无字段行', () => {
    const { events } = parseSseBuffer('\n\nunknown\n\n');
    expect(events).toHaveLength(0);
  });
});
