import dayjs from 'dayjs';
import relativeTime from 'dayjs/plugin/relativeTime';
import 'dayjs/locale/zh-cn';

dayjs.extend(relativeTime);
dayjs.locale('zh-cn');

export function formatDateTime(value?: string | null): string {
  return value ? dayjs(value).format('YYYY-MM-DD HH:mm:ss') : '—';
}

export function formatDate(value?: string | null): string {
  return value ? dayjs(value).format('YYYY-MM-DD') : '—';
}

export function formatRelative(value?: string | null): string {
  return value ? dayjs(value).fromNow() : '—';
}

export function shortId(value?: string | null, length = 8): string {
  if (!value) {
    return '—';
  }
  return value.length <= length ? value : `${value.slice(0, length)}…`;
}

export function prettyJson(value: unknown): string {
  if (value === null || value === undefined) {
    return '{}';
  }
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}
