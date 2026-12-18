import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { Bot, RefreshCw, Search, Send } from 'lucide-react';
import { apiClient } from '../../api/client';
import { isApiError, type ApiError, type OnboardingChat } from '../../api/types';
import { useI18n } from '../../i18n/I18nProvider';
import type { TranslationKey } from '../../i18n/translations';
import {
  chatTypeLabel,
  onboardingErrorMessage,
  type NormalizedOnboardingStatus,
} from '../../utils/onboarding';
import type { BotOnboardingStatus } from '../../api/types';

const DESTINATION_CHAT_TYPES = new Set(['group', 'supergroup', 'channel']);

const BOT_STATUS_KEYS: Record<BotOnboardingStatus, TranslationKey> = {
  unknown: 'onboarding.bot.status.unknown',
  checking: 'onboarding.bot.status.checking',
  present: 'onboarding.bot.status.present',
  not_started: 'onboarding.bot.status.not_started',
  start_requested: 'onboarding.bot.status.start_requested',
  error: 'onboarding.bot.status.error',
};

export interface DestinationPanelProps {
  data: NormalizedOnboardingStatus;
  busy: boolean;
  actionError: ApiError | null;
  pollError?: ApiError | null;
  rateRemaining: number;
  onCheckBot: () => Promise<unknown>;
  onStartBot: () => Promise<unknown>;
  onSaveDestination: (chatId: string) => Promise<unknown>;
}

export function DestinationPanel({
  data,
  busy,
  actionError,
  rateRemaining,
  onCheckBot,
  onStartBot,
  onSaveDestination,
}: DestinationPanelProps) {
  const { t } = useI18n();
  const bot = data.bot;
  const botStatus = bot?.status ?? 'unknown';
  const [pending, setPending] = useState<string | null>(null);
  const [query, setQuery] = useState('');
  const [items, setItems] = useState<OnboardingChat[]>([]);
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState(false);
  const [selectedId, setSelectedId] = useState<string | null>(
    data.destination?.id ?? null,
  );
  const [selectionError, setSelectionError] = useState<string | null>(null);
  const requestRef = useRef<AbortController | null>(null);
  const listRef = useRef<HTMLDivElement>(null);

  const disabled = busy || pending !== null || rateRemaining > 0;

  const loadChats = useCallback((search: string) => {
    requestRef.current?.abort();
    const controller = new AbortController();
    requestRef.current = controller;
    setLoading(true);
    setLoadError(false);
    apiClient
      .getOnboardingChats('destination', search.trim(), controller.signal)
      .then((response) => {
        if (controller.signal.aborted) return;
        const nextItems = Array.isArray(response.items) ? response.items : [];
        setItems(nextItems);
        setSelectedId((previous) => {
          if (previous) return previous;
          return nextItems.find((item) => item.selected)?.id ?? null;
        });
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        if (isApiError(error) && error.code === 'aborted') return;
        setLoadError(true);
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
  }, []);

  useEffect(() => {
    loadChats('');
    return () => requestRef.current?.abort();
  }, [loadChats]);

  const run = async (key: string, task: () => Promise<unknown>) => {
    if (pending !== null) return;
    setPending(key);
    try {
      await task();
    } finally {
      setPending(null);
    }
  };

  const handleSearch = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    loadChats(query);
  };

  const handleSave = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!selectedId) {
      setSelectionError(t('onboarding.destination.validation'));
      listRef.current?.focus();
      return;
    }
    setSelectionError(null);
    await run('save', () => onSaveDestination(selectedId));
  };

  const username = bot?.username
    ? bot.username.startsWith('@')
      ? bot.username
      : `@${bot.username}`
    : t('onboarding.bot.unknownUsername');

  return (
    <section
      className="card stack onboarding-panel"
      aria-labelledby="onboarding-destination-title"
    >
      <div className="section-heading-row">
        <div className="card-header">
          <h2 id="onboarding-destination-title">{t('onboarding.step.destination.title')}</h2>
          <p>{t('onboarding.destination.description')}</p>
        </div>
        {data.telegramLinked && (
          <span className="badge badge-success">
            {t('onboarding.telegramLinked')}: {t('onboarding.yes')}
          </span>
        )}
      </div>

      {actionError && (
        <div className="alert alert-danger" role="alert" aria-live="assertive">
          <p>{onboardingErrorMessage(t, actionError, rateRemaining)}</p>
          <p className="error-code">
            {t('settings.errorCode')}: {actionError.code}
          </p>
        </div>
      )}

      <section
        className="onboarding-subpanel stack"
        aria-labelledby="onboarding-bot-title"
      >
        <div className="section-heading-row">
          <div className="card-header">
            <h3 id="onboarding-bot-title" className="section-title">
              <Bot size={18} aria-hidden="true" />
              {t('onboarding.bot.title')}
            </h3>
            <p>{t('onboarding.bot.description')}</p>
          </div>
        </div>
        <dl className="status-list">
          <div className="status-row">
            <dt>{t('onboarding.bot.username')}</dt>
            <dd>{username}</dd>
          </div>
          <div className="status-row">
            <dt>{t('onboarding.bot.statusLabel')}</dt>
            <dd>
              <span
                className={`badge ${
                  botStatus === 'present'
                    ? 'badge-success'
                    : botStatus === 'error'
                      ? 'badge-danger'
                      : 'badge-accent'
                }`}
                role="status"
                aria-live="polite"
              >
                {t(BOT_STATUS_KEYS[botStatus])}
              </span>
            </dd>
          </div>
        </dl>
        {botStatus === 'start_requested' && bot?.username && (
          <p className="muted">
            {t('onboarding.bot.openHint', {
              username: bot.username.replace(/^@/, ''),
            })}
          </p>
        )}
        <div className="actions">
          <button
            type="button"
            className="button"
            onClick={() => void run('check', onCheckBot)}
            disabled={disabled}
          >
            <RefreshCw size={18} aria-hidden="true" />
            {pending === 'check'
              ? t('onboarding.bot.checking')
              : t('onboarding.bot.check')}
          </button>
          <button
            type="button"
            className="button button-primary"
            onClick={() => void run('start', onStartBot)}
            disabled={disabled}
          >
            <Send size={18} aria-hidden="true" />
            {pending === 'start'
              ? t('onboarding.bot.starting')
              : t('onboarding.bot.start')}
          </button>
        </div>
      </section>

      <section
        className="onboarding-subpanel stack"
        aria-labelledby="onboarding-destination-picker-title"
      >
        <h3 id="onboarding-destination-picker-title" className="section-title">
          {t('onboarding.destination.listLabel')}
        </h3>
        <form className="form-stack" role="search" onSubmit={handleSearch}>
          <div className="field">
            <label className="field-label" htmlFor="onboarding-destination-search">
              {t('onboarding.destination.searchLabel')}
            </label>
            <div className="secret-row">
              <input
                id="onboarding-destination-search"
                className="input"
                type="search"
                placeholder={t('onboarding.destination.searchPlaceholder')}
                value={query}
                onChange={(event) => setQuery(event.target.value)}
                autoComplete="off"
                disabled={disabled}
              />
              <button
                type="submit"
                className="button"
                disabled={disabled || loading}
              >
                <Search size={18} aria-hidden="true" />
                {t('onboarding.destination.searchAction')}
              </button>
            </div>
          </div>
        </form>

        {loading && (
          <div className="spinner-row" role="status">
            <span className="spinner" aria-hidden="true" />
            <span>{t('onboarding.destination.loading')}</span>
          </div>
        )}

        {loadError && (
          <div className="alert alert-danger" role="alert">
            <p>{t('onboarding.destination.error')}</p>
            <div className="actions">
              <button
                type="button"
                className="button"
                onClick={() => loadChats(query)}
              >
                <RefreshCw size={18} aria-hidden="true" />
                {t('onboarding.retry')}
              </button>
            </div>
          </div>
        )}

        {!loading && !loadError && items.length === 0 && (
          <p className="muted" role="status">
            {t('onboarding.destination.empty')}
          </p>
        )}

        {!loading && !loadError && items.length > 0 && (
          <div
            ref={listRef}
            className="chat-list"
            role="radiogroup"
            aria-label={t('onboarding.destination.listLabel')}
            tabIndex={-1}
          >
            {items.map((chat, index) => {
              const canPost = chat.canPost === true;
              const chatType = typeof chat.type === 'string' ? chat.type.toLowerCase() : '';
              const blocked =
                !canPost ||
                chat.isMember === false ||
                chat.isOwnerOrAdmin === false ||
                !DESTINATION_CHAT_TYPES.has(chatType);
              const inputId = `onboarding-destination-chat-${index}`;
              const selected = selectedId === chat.id;
              return (
                <div
                  key={chat.id}
                  className={`chat-item${blocked ? ' chat-item-disabled' : ''}`}
                >
                  <label className="chat-option" htmlFor={inputId}>
                    <input
                      id={inputId}
                      type="radio"
                      name="onboarding-destination-chat"
                      value={chat.id}
                      checked={selected}
                      disabled={blocked || disabled}
                      onChange={() => {
                        setSelectedId(chat.id);
                        setSelectionError(null);
                      }}
                    />
                    <span className="chat-option-body">
                      <span className="chat-title">{chat.title}</span>
                      <span className="chat-meta">
                        <span className="pill">{chatTypeLabel(t, chat.type)}</span>
                        {canPost && (
                          <span className="pill pill-success">
                            {t('onboarding.destination.canPost')}
                          </span>
                        )}
                        {chat.canPost === false && (
                          <span className="pill badge-danger">
                            {t('onboarding.destination.cannotPost')}
                          </span>
                        )}
                        {chat.canPost == null && (
                          <span className="pill">
                            {t('onboarding.destination.unknownPost')}
                          </span>
                        )}
                        {chat.isMember === false && (
                          <span className="pill badge-danger">
                            {t('onboarding.destination.notMember')}
                          </span>
                        )}
                      </span>
                    </span>
                  </label>
                </div>
              );
            })}
          </div>
        )}

        <form className="form-stack" onSubmit={handleSave} noValidate>
          {selectionError && (
            <p className="field-error" role="alert" aria-live="assertive">
              {selectionError}
            </p>
          )}
          <div className="actions">
            <button type="submit" className="button button-primary" disabled={disabled}>
              <Send size={18} aria-hidden="true" />
              {pending === 'save'
                ? t('onboarding.destination.saving')
                : t('onboarding.destination.save')}
            </button>
          </div>
        </form>
      </section>
    </section>
  );
}
