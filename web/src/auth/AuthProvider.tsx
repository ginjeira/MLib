import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { useNavigate } from 'react-router-dom';
import { apiClient, type ApiClient } from '../api/client';
import {
  ApiError,
  isApiError,
  type Account,
  type AuthPayload,
  type BootstrapRequest,
  type BootstrapResponse,
  type InviteAcceptRequest,
  type InviteAcceptResponse,
  type LoginRequest,
  type LoginResponse,
  type Profile,
  type SessionResponse,
} from '../api/types';

export type AuthStatus = 'loading' | 'anonymous' | 'authenticated';

export interface AuthContextValue {
  status: AuthStatus;
  account: Account | null;
  profile: Profile | null;
  csrfToken: string | null;
  setupRequired: boolean;
  bootstrapRequired: boolean;
  sessionError: ApiError | null;
  refresh: (signal?: AbortSignal) => Promise<SessionResponse | null>;
  login: (input: LoginRequest, signal?: AbortSignal) => Promise<LoginResponse>;
  bootstrap: (input: BootstrapRequest, signal?: AbortSignal) => Promise<BootstrapResponse>;
  acceptInvite: (input: InviteAcceptRequest, signal?: AbortSignal) => Promise<InviteAcceptResponse>;
  logout: () => Promise<void>;
}

const AuthContext = createContext<AuthContextValue | null>(null);

interface AuthProviderProps {
  children: ReactNode;
  client?: ApiClient;
  initialSession?: SessionResponse;
}

interface AuthState {
  status: AuthStatus;
  account: Account | null;
  profile: Profile | null;
  csrfToken: string | null;
  setupRequired: boolean;
  bootstrapRequired: boolean;
  sessionError: ApiError | null;
}

function stateFromSession(session: SessionResponse): AuthState {
  if (session.authenticated) {
    return {
      status: 'authenticated',
      account: session.account,
      profile: session.profile,
      csrfToken: session.csrfToken,
      setupRequired: session.setupRequired,
      bootstrapRequired: false,
      sessionError: null,
    };
  }
  return {
    status: 'anonymous',
    account: null,
    profile: null,
    csrfToken: null,
    setupRequired: false,
    bootstrapRequired: session.bootstrapRequired,
    sessionError: null,
  };
}

function toApiError(error: unknown): ApiError {
  return isApiError(error)
    ? error
    : new ApiError('Could not check the session.', { code: 'unknown', cause: error });
}

export function AuthProvider({ children, client = apiClient, initialSession }: AuthProviderProps) {
  const navigate = useNavigate();
  const [state, setState] = useState<AuthState>(() => {
    if (initialSession) {
      client.setCsrfToken(
        initialSession.authenticated ? initialSession.csrfToken : null,
      );
      return stateFromSession(initialSession);
    }
    return {
      status: 'loading',
      account: null,
      profile: null,
      csrfToken: null,
      setupRequired: false,
      bootstrapRequired: false,
      sessionError: null,
    };
  });
  const mountedRef = useRef(true);
  const initialRef = useRef(initialSession !== undefined);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const applyAuthenticatedPayload = useCallback(
    (payload: AuthPayload) => {
      client.setCsrfToken(payload.csrfToken);
      setState({
        status: 'authenticated',
        account: payload.account,
        profile: payload.profile,
        csrfToken: payload.csrfToken,
        setupRequired: payload.setupRequired,
        bootstrapRequired: false,
        sessionError: null,
      });
    },
    [client],
  );

  const refresh = useCallback(
    async (signal?: AbortSignal): Promise<SessionResponse | null> => {
      setState((previous) => ({
        ...previous,
        status: previous.status === 'authenticated' ? 'authenticated' : 'loading',
        sessionError: null,
      }));
      try {
        const session = await client.getSession(signal);
        if (signal?.aborted) return null;
        if (session.authenticated) {
          client.setCsrfToken(session.csrfToken);
        } else {
          client.setCsrfToken(null);
        }
        if (mountedRef.current) {
          setState(stateFromSession(session));
        }
        return session;
      } catch (error) {
        if (signal?.aborted) return null;
        const apiError = toApiError(error);
        if (apiError.code === 'aborted') return null;
        client.setCsrfToken(null);
        if (mountedRef.current) {
          setState({
            status: 'anonymous',
            account: null,
            profile: null,
            csrfToken: null,
            setupRequired: false,
            bootstrapRequired: false,
            sessionError: apiError,
          });
        }
        return null;
      }
    },
    [client],
  );

  useEffect(() => {
    if (initialRef.current) return;
    const controller = new AbortController();
    void refresh(controller.signal);
    return () => controller.abort();
  }, [refresh]);

  useEffect(() => {
    client.setUnauthorizedHandler(() => {
      void refresh();
    });
    return () => client.setUnauthorizedHandler(null);
  }, [client, refresh]);

  const login = useCallback(
    async (input: LoginRequest, signal?: AbortSignal) => {
      const response = await client.login(input, signal);
      applyAuthenticatedPayload(response);
      return response;
    },
    [client, applyAuthenticatedPayload],
  );

  const bootstrap = useCallback(
    async (input: BootstrapRequest, signal?: AbortSignal) => {
      const response = await client.bootstrap(input, signal);
      applyAuthenticatedPayload(response);
      return response;
    },
    [client, applyAuthenticatedPayload],
  );

  const acceptInvite = useCallback(
    async (input: InviteAcceptRequest, signal?: AbortSignal) => {
      const response = await client.acceptInvite(input, signal);
      applyAuthenticatedPayload(response);
      return response;
    },
    [client, applyAuthenticatedPayload],
  );

  const logout = useCallback(async () => {
    try {
      await client.logout();
    } catch {
      // Local state must still be cleared even if the server session expired.
    } finally {
      client.setCsrfToken(null);
      if (mountedRef.current) {
        setState({
          status: 'anonymous',
          account: null,
          profile: null,
          csrfToken: null,
          setupRequired: false,
          bootstrapRequired: false,
          sessionError: null,
        });
      }
      if (typeof window !== 'undefined') {
        window.dispatchEvent(new Event('mlib:logout'));
      }
      navigate('/login', { replace: true });
    }
  }, [client, navigate]);

  const value = useMemo<AuthContextValue>(
    () => ({
      status: state.status,
      account: state.account,
      profile: state.profile,
      csrfToken: state.csrfToken,
      setupRequired: state.setupRequired,
      bootstrapRequired: state.bootstrapRequired,
      sessionError: state.sessionError,
      refresh,
      login,
      bootstrap,
      acceptInvite,
      logout,
    }),
    [state, refresh, login, bootstrap, acceptInvite, logout],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const value = useContext(AuthContext);
  if (!value) throw new Error('useAuth must be used within AuthProvider');
  return value;
}

export function useOptionalAuth(): AuthContextValue | null {
  return useContext(AuthContext);
}
