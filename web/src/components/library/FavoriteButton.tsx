import { useState } from 'react';
import { Heart } from 'lucide-react';
import { useI18n } from '../../i18n/I18nProvider';

interface FavoriteButtonProps {
  liked: boolean;
  title: string;
  onToggle: () => void | Promise<void>;
  disabled?: boolean;
}

export function FavoriteButton({ liked, title, onToggle, disabled = false }: FavoriteButtonProps) {
  const { t } = useI18n();
  const [busy, setBusy] = useState(false);
  const label = liked
    ? t('library.favorite.remove', { title })
    : t('library.favorite.add', { title });

  const handleClick = async () => {
    if (busy || disabled) return;
    setBusy(true);
    try {
      await onToggle();
    } finally {
      setBusy(false);
    }
  };

  return (
    <button
      type="button"
      className={`icon-button favorite-button${liked ? ' favorite-active' : ''}`}
      aria-label={label}
      aria-pressed={liked}
      title={label}
      disabled={disabled || busy}
      onClick={() => void handleClick()}
    >
      <Heart size={18} aria-hidden="true" fill={liked ? 'currentColor' : 'none'} />
    </button>
  );
}
