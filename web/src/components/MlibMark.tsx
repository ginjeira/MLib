import { useId } from 'react';

interface MlibMarkProps {
  size?: number;
  className?: string;
}

export function MlibMark({ size = 40, className }: MlibMarkProps) {
  const gradientId = `mlib-mark-${useId().replace(/[^a-zA-Z0-9_-]/g, '')}`;
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 64 64"
      className={className}
      aria-hidden="true"
      focusable="false"
    >
      <defs>
        <linearGradient id={gradientId} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stopColor="#6d5df6" />
          <stop offset="1" stopColor="#0fb5a6" />
        </linearGradient>
      </defs>
      <rect width="64" height="64" rx="16" fill={`url(#${gradientId})`} />
      <path
        d="M17.6 43.5V21.8L32 35.8l14.4-14v21.7"
        fill="none"
        stroke="#f8fbff"
        strokeWidth="6.2"
        strokeLinecap="round"
        strokeLinejoin="round"
      />
      <circle cx="48.3" cy="15.7" r="4.2" fill="#ffd166" />
    </svg>
  );
}
