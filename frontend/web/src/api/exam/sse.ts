import { useUserStore } from '@/stores';

export interface SseEvent {
  event: string;
  data: string;
}

/** 后端接口基地址（与 src/utils/request.ts 保持一致，避免相对路径打到 Vite 自己身上） */
const API_BASE = String(import.meta.env.VITE_API_URL || '').replace(/\/+$/, '');

/** 把后端返回的相对资源路径（如 /exam/papers/2026/xxx.pdf、题图 PNG）拼成可访问地址 */
export function resolveApiUrl(path?: string | null): string {
  if (!path)
    return '';
  if (/^https?:\/\//i.test(path))
    return path;
  return `${API_BASE}${path.startsWith('/') ? '' : '/'}${path}`;
}

/**
 * 消费后端 text/event-stream 响应。
 * 后端 /exam/chat 使用命名事件（question / paper / done / error），
 * /chat/send 则将内容放在 data 的 JSON 中，这里统一按 SSE 规范逐事件回调。
 */
export async function streamSse(
  url: string,
  body: Record<string, unknown> | undefined,
  onEvent: (event: SseEvent) => void,
  signal?: AbortSignal,
): Promise<void> {
  const userStore = useUserStore();
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    'Accept': 'text/event-stream',
    'ClientID': import.meta.env.VITE_CLIENT_ID,
  };
  if (userStore.token)
    headers.authorization = `Bearer ${userStore.token}`;

  const response = await fetch(resolveApiUrl(url), {
    method: body ? 'POST' : 'GET',
    headers,
    body: body ? JSON.stringify(body) : undefined,
    signal,
  });

  if (!response.ok) {
    // 后端业务异常可能是 JSON（{msg: '...'}）也可能是纯文本，尽量把真实原因带出来
    let detail = '';
    try {
      const raw = await response.text();
      try {
        const parsed = JSON.parse(raw) as { msg?: string; message?: string; error?: string };
        detail = parsed.msg || parsed.message || parsed.error || '';
      }
      catch {
        detail = raw.slice(0, 200);
      }
    }
    catch (error) {
      console.debug('[exam] 读取错误详情失败', error);
    }
    throw new Error(detail ? `服务请求失败：${detail}` : `服务请求失败（HTTP ${response.status}）`);
  }
  if (!response.body)
    throw new Error('服务未返回数据流');

  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let eventName = '';
  const dataLines: string[] = [];

  const dispatch = () => {
    if (!eventName && dataLines.length === 0)
      return;
    onEvent({ event: eventName, data: dataLines.join('\n') });
    eventName = '';
    dataLines.length = 0;
  };

  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done)
        break;
      buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n');
      let boundary = buffer.indexOf('\n');
      while (boundary >= 0) {
        const line = buffer.slice(0, boundary);
        buffer = buffer.slice(boundary + 1);
        if (line === '') {
          dispatch();
        }
        else if (line.startsWith('event:')) {
          eventName = line.slice(6).trim();
        }
        else if (line.startsWith('data:')) {
          dataLines.push(line.slice(5).trimStart());
        }
        // 忽略注释行（:connected / :disconnected）与其他字段
        boundary = buffer.indexOf('\n');
      }
    }
    dispatch();
  }
  finally {
    reader.releaseLock();
  }
}
