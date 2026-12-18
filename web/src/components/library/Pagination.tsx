import { ChevronLeft, ChevronRight } from 'lucide-react';
import { useI18n } from '../../i18n/I18nProvider';

interface PaginationProps {
  total: number;
  limit: number;
  offset: number;
  onOffsetChange: (offset: number) => void;
  disabled?: boolean;
}

export function Pagination({ total, limit, offset, onOffsetChange, disabled = false }: PaginationProps) {
  const { t } = useI18n();
  const from = total === 0 ? 0 : offset + 1;
  const to = Math.min(offset + limit, total);
  const hasPrevious = offset > 0;
  const hasNext = offset + limit < total;

  return (
    <nav className="pagination" aria-label={t('library.pagination.label')}>
      <p className="pagination-summary" role="status" aria-live="polite">
        {t('library.pagination.summary', { from, to, total })}
      </p>
      <div className="pagination-actions">
        <button
          type="button"
          className="button"
          onClick={() => onOffsetChange(Math.max(0, offset - limit))}
          disabled={disabled || !hasPrevious}
        >
          <ChevronLeft size={18} aria-hidden="true" />
          {t('library.pagination.previous')}
        </button>
        <button
          type="button"
          className="button"
          onClick={() => onOffsetChange(offset + limit)}
          disabled={disabled || !hasNext}
        >
          {t('library.pagination.next')}
          <ChevronRight size={18} aria-hidden="true" />
        </button>
      </div>
    </nav>
  );
}
