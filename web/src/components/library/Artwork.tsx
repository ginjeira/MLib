import { useEffect, useState } from 'react';
import { MlibMark } from '../MlibMark';
import { artworkUrl } from '../../utils/artwork';

interface ArtworkProps {
  src?: string | null;
  alt: string;
  size?: 'sm' | 'md' | 'lg' | 'xl';
  className?: string;
}

export function Artwork({ src, alt, size = 'md', className }: ArtworkProps) {
  const [failed, setFailed] = useState(false);
  const resolved = artworkUrl(src);

  useEffect(() => {
    setFailed(false);
  }, [src]);

  const classes = `artwork artwork-${size}${className ? ` ${className}` : ''}`;

  if (!resolved || failed) {
    return (
      <span className={`${classes} artwork-fallback`} role="img" aria-label={alt}>
        <MlibMark size={size === 'sm' ? 24 : 40} />
      </span>
    );
  }

  return (
    <span className={classes}>
      <img
        src={resolved}
        alt={alt}
        loading="lazy"
        decoding="async"
        onError={() => setFailed(true)}
      />
    </span>
  );
}
