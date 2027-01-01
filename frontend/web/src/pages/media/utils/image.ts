import { renderExamPdfPage } from '@/api/exam';

export interface PdfPageImage {
  image: CompressedImage;
  page: number;
  totalPages: number;
}

function base64ToBlob(base64: string, type: string): Blob {
  const binary = atob(base64);
  // 用 Array.from 一次生成字节数组，避免按下标逐个写入
  const bytes = new Uint8Array(Array.from(binary, ch => ch.charCodeAt(0)));
  return new Blob([bytes], { type });
}

/** 上传 PDF 后由后端 PDFBox 渲染指定页，再复用图片压缩流程 */
export async function renderPdfPageImage(file: File, page: number): Promise<PdfPageImage> {
  const result = await renderExamPdfPage(file, page);
  const blob = base64ToBlob(result.imageBase64, 'image/jpeg');
  const pageFile = new File([blob], `pdf-page-${result.page}.jpg`, { type: 'image/jpeg' });
  const image = await compressExamImage(pageFile);
  return { image, page: result.page, totalPages: result.totalPages };
}

export interface CompressedImage {
  /** 不含 data URL 前缀的纯 base64，直接用于 /chat/send 的 image.dataBase64 */
  dataBase64: string;
  previewUrl: string;
  width: number;
  height: number;
  bytes: number;
}

const MAX_INPUT_BYTES = 20 * 1024 * 1024;
/** 整页 A4 试卷需保留小字、公式与手写字母，长边 2048px + 高质量 JPEG 供视觉模型识别 */
const MAX_EDGE = 2048;
const JPEG_QUALITY = 0.9;

function toBase64(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const result = String(reader.result || '');
      resolve(result.slice(result.indexOf(',') + 1));
    };
    reader.onerror = () => reject(new Error('图片读取失败'));
    reader.readAsDataURL(blob);
  });
}

/**
 * 上传前统一降采样：长边限制在 1280px 并转为 JPEG，减少视觉模型图像块消耗。
 * 不做插值放大，避免小图变模糊反而降低识别率。
 */
export async function compressExamImage(file: File): Promise<CompressedImage> {
  if (!/^image\/(?:jpeg|png|webp)$/i.test(file.type))
    throw new Error('仅支持 JPG、PNG、WEBP 格式的图片');
  if (file.size > MAX_INPUT_BYTES)
    throw new Error('图片不能超过 20 MB，请裁剪后重试');

  const bitmap = await createImageBitmap(file);
  const scale = Math.min(1, MAX_EDGE / Math.max(bitmap.width, bitmap.height));
  const width = Math.max(1, Math.round(bitmap.width * scale));
  const height = Math.max(1, Math.round(bitmap.height * scale));
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d');
  if (!ctx)
    throw new Error('浏览器不支持图片压缩');

  ctx.fillStyle = '#ffffff';
  ctx.fillRect(0, 0, width, height);
  ctx.drawImage(bitmap, 0, 0, width, height);
  bitmap.close();

  const blob = await new Promise<Blob>((resolve, reject) => {
    canvas.toBlob(result => result ? resolve(result) : reject(new Error('图片压缩失败')), 'image/jpeg', JPEG_QUALITY);
  });
  const dataBase64 = await toBase64(blob);
  return {
    dataBase64,
    previewUrl: URL.createObjectURL(blob),
    width,
    height,
    bytes: blob.size,
  };
}
