import QRCode from 'qrcode';

export async function renderQrDataUrl(
  link: string,
  options: { size?: number; margin?: number } = {},
): Promise<string> {
  const svg = await QRCode.toString(link, {
    type: 'svg',
    margin: options.margin ?? 1,
    width: options.size ?? 220,
  });
  return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;
}
