import { useCallback, useEffect, useRef, useState } from 'react';

/* Web Speech API chưa có trong lib.dom chuẩn của TypeScript nên khai báo tối thiểu ở đây. */
interface SpeechRecognitionResultLike { isFinal: boolean; 0: { transcript: string } }
interface SpeechRecognitionEventLike { resultIndex: number; results: ArrayLike<SpeechRecognitionResultLike> }
interface SpeechRecognitionLike {
  lang: string; continuous: boolean; interimResults: boolean;
  onresult: ((e: SpeechRecognitionEventLike) => void) | null;
  onerror: ((e: { error: string }) => void) | null;
  onend: (() => void) | null;
  start(): void; stop(): void; abort(): void;
}
type Ctor = new () => SpeechRecognitionLike;

function getCtor(): Ctor | null {
  if (typeof window === 'undefined') return null;
  const w = window as unknown as { SpeechRecognition?: Ctor; webkitSpeechRecognition?: Ctor };
  return w.SpeechRecognition ?? w.webkitSpeechRecognition ?? null;
}

const ERRORS: Record<string, string> = {
  'not-allowed': 'Trình duyệt chưa được cấp quyền dùng micro.',
  'service-not-allowed': 'Trình duyệt chưa được cấp quyền dùng micro.',
  'no-speech': 'Không nghe thấy giọng nói, hãy thử lại.',
  'audio-capture': 'Không tìm thấy micro.',
  network: 'Lỗi mạng khi nhận dạng giọng nói.',
};

/**
 * Chuyển giọng nói tiếng Việt thành chữ bằng Web Speech API của trình duyệt (Chrome/Edge; Safari một phần).
 * {@code onText(finalText, interimText)} được gọi liên tục khi đang nói; trả {@code supported=false} nếu trình duyệt không hỗ trợ.
 */
export function useSpeechInput(onText: (finalText: string, interim: string) => void) {
  const [supported] = useState(() => getCtor() !== null);
  const [listening, setListening] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const rec = useRef<SpeechRecognitionLike | null>(null);
  const cb = useRef(onText);
  cb.current = onText;

  const stop = useCallback(() => { rec.current?.stop(); }, []);

  const start = useCallback(() => {
    const C = getCtor();
    if (!C || rec.current) return;
    const r = new C();
    r.lang = 'vi-VN';
    r.continuous = true;
    r.interimResults = true;
    let finalText = '';
    r.onresult = (e) => {
      let interim = '';
      for (let i = e.resultIndex; i < e.results.length; i++) {
        const res = e.results[i];
        if (res.isFinal) finalText += res[0].transcript;
        else interim += res[0].transcript;
      }
      cb.current(finalText, interim);
    };
    r.onerror = (e) => { setError(ERRORS[e.error] ?? 'Không nhận dạng được giọng nói.'); };
    r.onend = () => { rec.current = null; setListening(false); };
    setError(null);
    rec.current = r;
    try { r.start(); setListening(true); } catch { rec.current = null; setListening(false); }
  }, []);

  useEffect(() => () => { rec.current?.abort(); }, []);

  return { supported, listening, error, start, stop };
}
